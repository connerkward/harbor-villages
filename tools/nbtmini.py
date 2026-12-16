"""Minimal NBT reader/writer (gzip, big-endian) for rewriting block ids in structure .nbt files. No dependencies.

Values are tagged tuples (type_id, payload) so a read -> write round trip is lossless."""
import gzip
import io
import struct

END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTE_ARRAY, STRING, LIST, COMPOUND, INT_ARRAY, LONG_ARRAY = range(13)


def loads(data):
    if data[:2] == b'\x1f\x8b':
        data = gzip.decompress(data)
    s = io.BytesIO(data)

    def rd(fmt):
        return struct.unpack(fmt, s.read(struct.calcsize(fmt)))[0]

    def rstr():
        return s.read(rd('>H')).decode('utf-8', 'surrogatepass')

    def payload(t):
        if t == BYTE: return rd('>b')
        if t == SHORT: return rd('>h')
        if t == INT: return rd('>i')
        if t == LONG: return rd('>q')
        if t == FLOAT: return rd('>f')
        if t == DOUBLE: return rd('>d')
        if t == BYTE_ARRAY: return s.read(rd('>i'))
        if t == STRING: return rstr()
        if t == LIST:
            it = s.read(1)[0]
            n = rd('>i')
            return (it, [payload(it) for _ in range(n)])
        if t == COMPOUND:
            d = {}
            while True:
                tt = s.read(1)[0]
                if tt == END:
                    return d
                k = rstr()
                d[k] = (tt, payload(tt))
        if t == INT_ARRAY:
            n = rd('>i')
            return list(struct.unpack('>%di' % n, s.read(4 * n)))
        if t == LONG_ARRAY:
            n = rd('>i')
            return list(struct.unpack('>%dq' % n, s.read(8 * n)))
        raise ValueError('bad tag %d' % t)

    t = s.read(1)[0]
    name = rstr()
    return name, (t, payload(t))


def dumps(name, root):
    out = io.BytesIO()

    def wstr(v):
        b = v.encode('utf-8', 'surrogatepass')
        out.write(struct.pack('>H', len(b)) + b)

    def payload(t, v):
        if t == BYTE: out.write(struct.pack('>b', v))
        elif t == SHORT: out.write(struct.pack('>h', v))
        elif t == INT: out.write(struct.pack('>i', v))
        elif t == LONG: out.write(struct.pack('>q', v))
        elif t == FLOAT: out.write(struct.pack('>f', v))
        elif t == DOUBLE: out.write(struct.pack('>d', v))
        elif t == BYTE_ARRAY: out.write(struct.pack('>i', len(v)) + v)
        elif t == STRING: wstr(v)
        elif t == LIST:
            it, items = v
            out.write(bytes([it]) + struct.pack('>i', len(items)))
            for x in items:
                payload(it, x)
        elif t == COMPOUND:
            for k, (tt, vv) in v.items():
                out.write(bytes([tt]))
                wstr(k)
                payload(tt, vv)
            out.write(b'\x00')
        elif t == INT_ARRAY: out.write(struct.pack('>i', len(v)) + struct.pack('>%di' % len(v), *v))
        elif t == LONG_ARRAY: out.write(struct.pack('>i', len(v)) + struct.pack('>%dq' % len(v), *v))
        else: raise ValueError(t)

    t, v = root
    out.write(bytes([t]))
    wstr(name)
    payload(t, v)
    return gzip.compress(out.getvalue(), mtime=0)


def palette_entries(root):
    """Every palette entry compound (dict with 'Name') in a structure root; handles `palette` and `palettes`."""
    c = root[1]
    lists = []
    if 'palette' in c:
        lists.append(c['palette'][1])
    if 'palettes' in c:
        lists.extend(c['palettes'][1][1])
    for _it, items in lists:
        yield from items
