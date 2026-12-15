import unittest
from model import Checker, Fault, RX, TX, LIMIT, Ring, descriptor, done, index, rings


class TestModel(unittest.TestCase):
    def test_replay(self):
        for both in (False, True):
            qs = rings()[:1 + both]
            m = Checker(*qs)
            self.assertIsNone(m.data(42, LIMIT + 0x200080, 64, True))
            for q in qs:
                a = 0x200080 if q.kind == RX else 0x300080
                pointer = a + index(q.kind, 0) * LIMIT
                desc = descriptor(q.kind, a, 64)
                for _ in range(2):
                    encoded = m.fetch(42, q.base, desc)
                    self.assertEqual(encoded, pointer.to_bytes(8, 'little') + desc[8:])
                self.assertEqual(m.generation[q.kind, 0], 1)
                self.assertEqual(m.data(42, pointer, 64, q.kind == RX), a)
                keys = m.complete(42, q.base, done(q.kind))
                self.assertIsNone(m.data(42, pointer, 1, q.kind == RX))
                with self.assertRaises(BlockingIOError):
                    m.fetch(42, q.base, desc)
                m.response(keys)
            self.assertEqual(m.denied, 2 + both)
            self.assertFalse(m.entries)

    def test_conflicts(self):
        m = Checker(*rings())
        desc = descriptor(RX, 0x200080, 0)
        for data, error in [(desc * 2, 6), (descriptor(RX, LIMIT-1, 0), 2),
                            (descriptor(RX, 0x110000, 0), 6)]:
            with self.assertRaisesRegex(Fault, str(error)):
                m.fetch(42, 0x100000, data)
            self.assertFalse(m.entries)
        m.fetch(42, 0x100000, desc)
        with self.assertRaisesRegex(Fault, '3'):
            m.fetch(42, 0x100000, descriptor(RX, 0x210000, 0))
        m.response(m.complete(42, 0x100000, done(RX)))
        m.fetch(42, 0x100000, desc)
        self.assertEqual(m.generation[RX, 0], 2)

    def test_bounds(self):
        with self.assertRaisesRegex(Fault, '1'):
            Checker(rings()[0], Ring(42, 0x100000, 1024, TX, 0))
        for n in (64, 128, 256, 512):
            m = Checker(*reversed(rings(n)))
            for q in rings(n):
                for s in range(n):
                    a = (q.kind << 32) + s * 2048
                    raw = descriptor(q.kind, a, 64)
                    p = int.from_bytes(m.fetch(42, q.base + s*16, raw)[:8], 'little')
                    self.assertEqual(p, a + (s + (1 if q.kind == RX else 513)) * LIMIT)
                end = (q.capacity or 64) - 1
                self.assertEqual(m.data(42, p+end, 1, q.kind == RX), a+end)
                self.assertIsNone(m.data(42, p+end, 2, q.kind == RX))
                self.assertIsNone(m.data(43, p, 1, q.kind == RX))
            self.assertEqual(len(m.entries), 2*n)

    def test_expanded_reads(self):
        m = Checker(*rings())
        base = 0x107339a80
        raw = descriptor(TX, base, 1500)
        tp = int.from_bytes(m.fetch(42, 0x110000, raw)[:8], 'little')
        fill = bytes(range(1, 97))
        out = m.read_burst(42, tp + 1408, 6, 16, fill)
        self.assertEqual(out, fill[:92] + b'\x00' * 4)
        self.assertIsNone(m.read_burst(42, tp + 1408, 7, 16, bytes(112)))
        self.assertIsNone(m.data(42, tp + 1500, 4, False, beat=4))
        m.response(m.complete(42, 0x110000, done(TX)))
        tp2 = int.from_bytes(m.fetch(42, 0x110000, descriptor(TX, 0x300087, 12))[:8], 'little')
        both = m.read_burst(42, tp2 - 7, 2, 16, bytes([0xff]) * 32)
        self.assertEqual(both, b'\x00' * 7 + b'\xff' * 12 + b'\x00' * 13)
        self.assertIsNone(m.data(42, tp2 - 23, 16, False, beat=16))
        self.assertEqual(m.denied, 3)


if __name__ == '__main__':
    unittest.main()
