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
                encoded = m.fetch(42, q.base, desc)
                self.assertEqual(encoded, pointer.to_bytes(8, 'little') + desc[8:])
                with self.assertRaisesRegex(Fault, '3'):
                    m.fetch(42, q.base, desc)
                self.assertEqual(m.data(42, pointer, 64, q.kind == RX), a)
                keys = m.complete(42, q.base, done(q.kind))
                self.assertIsNone(m.data(42, pointer, 1, q.kind == RX))
                m.response(keys)
            self.assertEqual(m.denied, 2 + both)
            self.assertFalse(m.entries)

    def test_conflicts(self):
        m = Checker(*rings())
        desc = descriptor(RX, 0x200080, 0)
        for data, error in [(descriptor(RX, LIMIT-1, 0), 2),
                            (descriptor(RX, 0x110000, 0), 6)]:
            with self.assertRaisesRegex(Fault, str(error)):
                m.fetch(42, 0x100000, data)
            self.assertFalse(m.entries)
        m.fetch(42, 0x100000, desc)
        with self.assertRaisesRegex(Fault, '3'):
            m.fetch(42, 0x100000, descriptor(RX, 0x210000, 0))
        m.response(m.complete(42, 0x100000, done(RX)))
        with self.assertRaisesRegex(Fault, '3'):
            m.fetch(42, 0x100000, desc)
        m.fetch(42, 0x100010, desc)
        self.assertEqual(m.data(42, 2*LIMIT + 0x200080, 64, True), 0x200080)

    def test_prefix_commit(self):
        m = Checker(*rings())
        good = descriptor(RX, 0x200080, 0)
        with self.assertRaisesRegex(Fault, '6'):
            m.fetch(42, 0x100000, good + descriptor(RX, 0x100000, 0) + good)
        self.assertEqual(list(m.entries), [(RX, 0)])
        self.assertTrue(m.entries[RX, 0].write)
        self.assertFalse(m.entries[RX, 0].read)

    def test_shared_mappings(self):
        m = Checker(*rings())
        base = 0x200080
        a, b = 513 * LIMIT + base, 514 * LIMIT + base
        tx = descriptor(TX, base, 64)
        m.fetch(42, 0x110000, tx + descriptor(TX, base, 128))
        m.fetch(42, 0x100000, descriptor(RX, base, 0))
        self.assertEqual(m.data(42, a, 64, False), base)
        self.assertIsNone(m.data(42, a + 64, 1, False))
        self.assertEqual(m.data(42, b + 64, 1, False), base + 64)
        keys = m.complete(42, 0x110000, done(TX))
        self.assertIsNone(m.data(42, a, 1, False))
        m.fetch(42, 0x110020, tx)
        m.response(keys)
        self.assertEqual(m.data(42, b, 64, False), base)
        self.assertEqual(m.data(42, LIMIT + base, 64, True), base)
        self.assertIsNone(m.data(42, b, 64, True))

    def test_dynamic_tx(self):
        for n in (64, 128, 256, 512):
            m = Checker(*rings(n))
            for span in (1, 7, 32, n - 42, 5, 13):
                start = m.tx_head
                order = [(start+i) % n for i in range(span)]
                for slot in order:
                    m.fetch(42, 0x110000+16*slot, descriptor(TX, 0x300080, 64, slot == order[-1]))
                keys = m.complete(42, 0x110000+16*order[-1], done(TX))
                self.assertEqual(keys, [(TX, s) for s in order])
                self.assertEqual(m.tx_head, (start+span) % n)
                self.assertFalse(m.entries)
                m.response(keys)
                self.assertEqual(m.tx_head, (start+span) % n)
                self.assertFalse(m.entries)
            with self.assertRaisesRegex(Fault, '3'):
                m.fetch(42, 0x110000+16*(m.tx_head+1), descriptor(TX, 0x300080, 64))
            m.fetch(42, 0x110000+16*m.tx_head, descriptor(TX, 0x300080, 64))
            with self.assertRaisesRegex(Fault, '3'):
                m.complete(42, 0x110000+16*(m.tx_head+1), done(TX))
            self.assertEqual(list(m.entries), [(TX, m.tx_head)])

    def test_failed_tx_response(self):
        m = Checker(*rings())
        m.fetch(42, 0x110000, descriptor(TX, 0x300080, 64)*3)
        keys = m.complete(42, 0x110020, done(TX))
        with self.assertRaisesRegex(Fault, '5'):
            m.response(keys, False)
        self.assertEqual(m.tx_head, 3)
        self.assertFalse(m.entries)

    def test_dd_prefix_and_late_response(self):
        m = Checker(*rings())
        tx = descriptor(TX, 0x300080, 64)
        m.fetch(42, 0x110000, tx*4)
        with self.assertRaisesRegex(Fault, '3'):
            m.complete(42, 0x110010, done(TX) + bytes(16) + done(TX))
        self.assertEqual(m.tx_head, 2)
        self.assertEqual(list(m.entries), [(TX, 2), (TX, 3)])
        m = Checker(*rings(64))
        for i in range(64):
            m.fetch(42, 0x100000+16*i, descriptor(RX, 0x200080, 0))
        with self.assertRaisesRegex(Fault, '3'):
            m.complete(42, 0x100010, done(RX))
        old = m.complete(42, 0x100000, done(RX))
        for start,n in [(1,31),(32,32)]:
            m.complete(42, 0x100000+16*start, done(RX)*n)
        m.fetch(42, 0x100000, descriptor(RX, 0x202083, 0))
        m.response(old)
        self.assertEqual(m.data(42, LIMIT+0x202083, 16, True, 16), 0x202083)
        self.assertEqual(m.write_strobes(42, LIMIT+0x202880, 16, [65535, 65535]), [7, 0])

    def test_clipped_writes(self):
        m = Checker(*rings())
        m.fetch(42, 0x100000, descriptor(RX, 0x200083, 0))
        addr = LIMIT + 0x200080
        self.assertEqual(m.write_strobes(42, addr-16, 16, [65535]*3), [0, 0xfff8, 65535])
        self.assertEqual(m.write_strobes(42, addr+2048, 16, [9]), [1])
        self.assertEqual(m.write_strobes(42, addr+1, 4, [7, 0xf0]), [0, 0xf0])
        self.assertIsNone(m.write_strobes(42, addr+2051, 16, [65535]))
        self.assertEqual(m.denied, 1)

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
                # The last RX slot ends at a 4 KiB boundary. Crossing
                # pages is invalid even if the first byte is authorized.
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
        tp2 = int.from_bytes(m.fetch(42, 0x110010, descriptor(TX, 0x300087, 12))[:8], 'little')
        both = m.read_burst(42, tp2 - 7, 2, 16, bytes([0xff]) * 32)
        self.assertEqual(both, b'\x00' * 7 + b'\xff' * 12 + b'\x00' * 13)
        self.assertIsNone(m.data(42, tp2 - 23, 16, False, beat=16))
        self.assertEqual(m.denied, 3)


if __name__ == '__main__':
    unittest.main()
