"""Independent transaction-level oracle for offloading, with deterministic RTL vectors."""
from dataclasses import dataclass
from random import Random
from struct import pack, unpack
import sys

LIMIT = 1 << 48
RX, TX = 1, 2
MASK = LIMIT - 1


class Fault(Exception):
    """First-error code, as exposed through ERROR."""


@dataclass(frozen=True)
class Ring:
    source: int
    base: int
    size: int  # bytes
    kind: int
    capacity: int

    @property
    def end(self):
        return self.base + self.size


@dataclass(frozen=True)
class Grant:
    base: int
    length: int
    read: bool
    write: bool

    @property
    def end(self):
        return self.base + self.length


def index(kind, slot):
    return (kind - 1) * 512 + slot + 1


class Checker:
    def __init__(self, *rings):
        enabled = [q for q in rings if q.kind]
        self.rings = {q.kind: q for q in enabled}
        if (len(self.rings) != len(enabled) or len({q.source for q in enabled}) != 1
                or any(q.kind not in (RX, TX) or q.base < 0 or q.base % 128 or q.end > LIMIT
                       or q.size not in (1024, 2048, 4096, 8192)
                       or q.capacity != (2048 if q.kind == RX else 0) for q in enabled)
                or any(q != t and q.base < t.end and t.base < q.end
                       for q in enabled for t in enabled)):
            raise Fault(1)
        self.entries = {}
        self.denied = 0
        self.tx_head = 0
        self.rx_head = 0
        self.next_fetch = {RX: 0, TX: 0}

    def slots(self, source, addr, size):
        for q in self.rings.values():
            if (source == q.source and q.base <= addr and addr + size <= q.end
                    and addr % 16 == size % 16 == 0 and 0 < size <= 512):
                return q, [(q.kind, s) for s in range((addr - q.base) // 16,
                                                       (addr + size - q.base) // 16)]
        raise Fault(4)

    def fetch(self, source, addr, data):
        q, keys = self.slots(source, addr, len(data))
        if keys[0][1] != self.next_fetch[q.kind] or any(key in self.entries for key in keys):
            raise Fault(3)
        result = bytearray(data)
        for i, key in enumerate(keys):
            pos = 16 * i
            base, cmd, aux = unpack('<QII', data[pos:pos + 16])
            size = q.capacity if q.kind == RX else cmd & 65535
            if (base + size > LIMIT or (q.kind == RX and (cmd or aux))
                    or (q.kind == TX and (not 0 < size <= 1514
                        or cmd >> 16 not in (0x2330, 0x2b30) or aux != size << 14))):
                raise Fault(2)
            if any(r.base < base + size and base < r.end for r in self.rings.values()):
                raise Fault(6)
            self.entries[key] = Grant(base, size, q.kind == TX, q.kind == RX)
            self.next_fetch[q.kind] = (key[1]+1) % (q.size//16)
            result[pos+6:pos+8] = pack('<H', index(*key))
        return bytes(result)

    def data(self, source, addr, size, write, beat=1):
        tag, base = divmod(addr, LIMIT)
        kind = RX if write else TX
        entry = next((v for key, v in self.entries.items()
                      if key[0] == kind and tag == index(*key)), None)
        if entry and (entry.write if write else entry.read) and source == self.rings[kind].source and size > 0:
            if beat in (1, 2, 4, 8, 16) and size % beat == 0:
                aligned = base & ~(beat - 1)
                end = aligned + size
                if (0 < size <= 512 and (base >> 12) == ((end - 1) >> 12)
                        and (base < entry.end and end > entry.base if write else
                             base < entry.end and aligned + beat > entry.base and end - beat < entry.end)):
                    return base
        self.denied = min(0xffffffff, self.denied + 1)
        return None

    def write_strobes(self, source, addr, beat, strobes):
        start = self.data(source, addr, len(strobes) * beat, True, beat)
        if start is None:
            return None
        entry = self.entries[RX, (addr >> 48) - 1]
        masks = []
        pos = start & ~(beat - 1)
        for strobe in strobes:
            lanes = sum(1 << (a % 16) for a in range(pos, pos + beat)
                        if start <= a and entry.base <= a < entry.end)
            masks.append(strobe & lanes)
            pos += beat
        return masks

    def read_burst(self, source, addr, beats, beat, memory):
        if beats <= 0 or len(memory) != beats * 16 or self.data(source, addr, beats * beat, False, beat) is None:
            return None
        base = addr & MASK
        aligned = base & ~(beat - 1)
        entry = self.entries[TX, (addr >> 48) - 513]
        out = bytearray(beats * 16)
        offset = aligned & 15
        row_base = base & ~15
        for k in range(beats):
            lo = (base & 15) if k == 0 else (offset & 15)
            hi = (offset & 15) + beat
            line = row_base + (offset & ~15)
            for i in range(lo, hi):
                if entry.base <= line + i < entry.end:
                    out[k * 16 + i] = memory[k * 16 + i]
            offset += beat
        return bytes(out)

    def complete(self, source, addr, data):
        q, keys = self.slots(source, addr, len(data))
        committed = []
        for i, key in enumerate(keys):
            _, status, tail = unpack('<QII', data[i*16:i*16+16])
            if not (status if q.kind == RX else tail) & 1:
                raise Fault(3)
            if q.kind == RX and key[1] != self.rx_head:
                raise Fault(3)
            covered = [key]
            if q.kind == TX:
                count = q.size // 16
                span = (key[1] - self.tx_head) % count + 1
                covered = [(TX, (self.tx_head + j) % count) for j in range(span)]
            if any(k not in self.entries for k in covered):
                raise Fault(3)
            if q.kind == RX and (not status & 2 or tail & 65535 > q.capacity):
                raise Fault(2)
            for k in covered:
                del self.entries[k]
            committed.extend(covered)
            if q.kind == TX:
                self.tx_head = (key[1] + 1) % count
            else:
                self.rx_head = (key[1] + 1) % (q.size//16)
        return committed

    def response(self, keys, ok=True):
        # A delayed B carries no authority over a new occupant of a slot.
        if not ok:
            raise Fault(5)


def descriptor(kind, base, length, rs=True):
    return pack('<QII', base, 0, 0) if kind == RX else pack('<QII', base, (0x2b300000 if rs else 0x23300000) | length, length << 14)


def done(kind):
    return pack('<QII', 0, 3, 64) if kind == RX else pack('<QII', 0, 0, 1)


def rings(n=512):
    return Ring(0x2a, 0x100000, n * 16, RX, 2048), Ring(0x2a, 0x110000, n * 16, TX, 0)


def vectors(stream):
    """Each line describes one observed bus transaction and its expected result."""
    rng = Random(82599)
    m = Checker(*rings())
    for turn in range(2):
        for slot, buffer in enumerate(rng.sample(range(512), 512)):
            for q in rings():
                address = q.base + 16 * slot
                base = 0x200080 + q.kind * 0x800000 + 4096 * buffer + turn * 0x2000000
                length = q.capacity or rng.randint(64, 1514)
                data = descriptor(q.kind, base, length)
                encoded = m.fetch(q.source, address, data)
                pointer = int.from_bytes(encoded[:8], 'little')
                print('F', address, base, length, pointer, file=stream)
                write = q.kind == RX
                for a, w in [(pointer + rng.randrange(length), write),
                             (pointer + length, write), (pointer, not write)]:
                    expected = m.data(q.source, a, 1, w)
                    print('W' if w else 'R', a, int(expected is not None), file=stream)
                m.response(m.complete(q.source, address, done(q.kind)))
                print('D', address, file=stream)
                assert m.data(q.source, pointer, 1, write) is None
                print('W' if write else 'R', pointer, 0, file=stream)
    print('N', m.denied, file=stream)


if __name__ == '__main__':
    vectors(sys.stdout)
