// The bus oracle observes both sides of the unmodified MPSoC wrapper.
#include "Vdbchecker_wrapper.h"
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>
#ifdef PMD_ABI
#include "ixgbe_offloading_ctrl.h"
#endif
#ifndef DEVICE
#define DEVICE 42
#endif

#define U(x) dut.s_axi_io_rx_##x
#define M(x) dut.m_axi_io_rx_##x
#define C(x) dut.s_axil_ctrl_##x
#define CHECK(x) do { if (!(x)) { std::cerr << "cycle " << cycles << " line " \
    << __LINE__ << " failed: " << #x << " vector=" << vectorNo << std::endl; std::abort(); } } while (0)
using u64 = uint64_t;
using Word = std::array<uint32_t, 4>;
constexpr u64 RX = 0x100000, TX = 0x110000, BASE = 0x200080, TBASE = 0x300080;
constexpr u64 TAG = 1ull << 48, MASK = TAG - 1;
constexpr u64 RP = TAG + BASE, TP = 513 * TAG + TBASE;
const Word rxdd{0, 0, 3, 64}, txdd{0, 0, 0, 1};
Vdbchecker_wrapper dut;
u64 cycles = 0, vectorNo = 0;
bool expectAR = false, expectAW = false, expectW = false;

void eval() {
    dut.clock = 0;
    dut.eval();
}
void tick(int n = 1) {
    while (n--) {
        eval();
        if (!dut.reset) {
            CHECK(!dut.m_axi_dbte_arvalid && !dut.m_axi_dbte_awvalid && !dut.m_axi_dbte_wvalid);
            CHECK(expectAR || !M(arvalid));
            CHECK(expectAW || !M(awvalid));
            CHECK(expectW || !M(wvalid));
        }
        dut.clock = 1;
        dut.eval();
        ++cycles;
    }
    eval();
}
#define WAIT(x) do { eval(); unsigned timeout = 50000; while (!(x)) { CHECK(--timeout); tick(); } } while (0)
void reset() {
    dut.reset = 1;
    tick(3);
    dut.reset = 0;
    tick();
}
void mmio(unsigned off, uint32_t v, int resp = 0, int strb = 15) {
    C(awaddr) = 0x81000000 + off;
    C(wdata) = v;
    C(wstrb) = strb;
    C(wvalid) = 1;
    WAIT(C(wready)); tick(); C(wvalid) = 0;
    C(awvalid) = 1;
    WAIT(C(awready)); tick(); C(awvalid) = 0;
    WAIT(C(bvalid)); CHECK(C(bresp) == resp);
    C(bready) = 1; tick(); C(bready) = 0;
}
unsigned reg(unsigned off, int resp = 0) {
    C(araddr) = off;
    C(arvalid) = 1;
    WAIT(C(arready)); tick(); C(arvalid) = 0;
    WAIT(C(rvalid)); CHECK(C(rresp) == resp);
    unsigned value = C(rdata);
    C(rready) = 1; tick(); C(rready) = 0;
    return value;
}
void config(int n = 512, bool both = true, bool swap = false, unsigned high = 0) {
    reset();
    CHECK(reg(4) == 0);
    for (int tx = 0; tx <= int(both); ++tx) {
        uint32_t values[] = {DEVICE, uint32_t(tx ? TX : RX), high, unsigned(n * 16),
                             unsigned(tx + 1), tx ? 0u : 2048u};
        for (int i = 0; i < 6; ++i) {
            unsigned offset = 0x100 + 32 * (tx ^ swap) + 4*i;
            mmio(offset, values[i]);
            CHECK(reg(offset) == values[i]);
        }
    }
}
void start() { mmio(0, 1); CHECK(reg(4) == 1); }
void clear() {
    mmio(0, 2);
    CHECK(reg(4) == 3);
    mmio(0, 4);
    CHECK(reg(4) == 0 && reg(8) == 0 && reg(24) == 0 && reg(0x104) == 0);
}
void fault(int code) { CHECK(reg(4) == 4 && reg(8) == unsigned(code)); }

Word desc(u64 p, unsigned len = 0) {
    return {uint32_t(p), uint32_t(p >> 32), len ? 0x2b300000 | len : 0, len << 14};
}
Word laneWord(Word w, unsigned mask) {
    for (int i = 0; i < 16; ++i)
        if (!(mask & (1 << i))) w[i/4] &= ~(0xffu << (8 * (i%4)));
    return w;
}
void ar(u64 a, int size = 4, int beats = 1, int id = 7, int burst = 1) {
    U(arid) = id; U(araddr) = a; U(arsize) = size; U(arlen) = beats-1; U(arburst) = burst;
    U(arvalid) = 1; WAIT(U(arready)); tick(); U(arvalid) = 0;
}
void memoryAR() {
    expectAR = true;
    WAIT(M(arvalid));
    CHECK(M(araddr) == (U(araddr) & MASK) && M(arid) == U(arid));
    CHECK(M(arsize) == U(arsize) && M(arlen) == U(arlen) && M(arburst) == 1);
    tick(2); CHECK(M(arvalid) && M(araddr) == (U(araddr) & MASK));
    M(arready) = 1; tick(); M(arready) = 0;
    expectAR = false;
}
void memoryR(Word data, bool last = true, int resp = 0) {
    std::copy(data.begin(), data.end(), &M(rdata)[0]);
    M(rid) = U(arid); M(rlast) = last; M(rresp) = resp;
    M(rvalid) = 1; WAIT(M(rready)); tick(); M(rvalid) = 0;
}
void r(Word data, bool last = true, int resp = 0) {
    WAIT(U(rvalid)); tick(2);
    CHECK(U(rvalid) && U(rid) == U(arid) && U(rlast) == last && U(rresp) == resp);
    CHECK(std::equal(data.begin(), data.end(), &U(rdata)[0]));
    U(rready) = 1; tick(); U(rready) = 0;
}
void aw(u64 a, int size = 4, int beats = 1, int id = 3) {
    U(awid) = id; U(awaddr) = a; U(awsize) = size; U(awlen) = beats-1; U(awburst) = 1;
    U(awvalid) = 1; WAIT(U(awready)); tick(); U(awvalid) = 0;
}
void w(Word data, int mask = 65535, bool last = true) {
    U(wstrb) = mask; U(wlast) = last;
    std::copy(data.begin(), data.end(), &U(wdata)[0]);
    U(wvalid) = 1; WAIT(U(wready)); tick(); U(wvalid) = 0;
}
void forward(const std::vector<Word>& data, int mask = 65535) {
    expectAW = expectW = true;
    // Stress a downstream slave that takes every W beat before accepting AW.
    for (unsigned i = 0; i < data.size(); ++i) {
        WAIT(M(wvalid)); tick();
        CHECK(M(wvalid) && M(wlast) == (i+1 == data.size()) && M(wstrb) == mask);
        CHECK(std::equal(data[i].begin(), data[i].end(), &M(wdata)[0]));
        M(wready) = 1; tick(); M(wready) = 0;
    }
    expectW = false;
    WAIT(M(awvalid));
    CHECK(M(awaddr) == (U(awaddr) & MASK) && M(awid) == U(awid));
    CHECK(M(awsize) == U(awsize) && M(awlen) == U(awlen) && M(awburst) == 1);
    M(awready) = 1; tick(); M(awready) = 0;
    expectAW = false;
}
void memoryB(int resp = 0) {
    M(bid) = U(awid); M(bresp) = resp; M(bvalid) = 1;
    WAIT(M(bready)); tick(); M(bvalid) = 0;
}
void b(int resp = 0) {
    WAIT(U(bvalid)); tick(2);
    CHECK(U(bvalid) && U(bid) == U(awid) && U(bresp) == resp);
    U(bready) = 1; tick(); U(bready) = 0;
}
void sendWrite(u64 a, Word data, bool allowed = true, int size = 4, int mask = 65535, int id = 3) {
    if (cycles % 2) { w(data, mask); tick(); aw(a, size, 1, id); }
    else { aw(a, size, 1, id); tick(); w(data, mask); }
    if (allowed) { forward({data}, mask); memoryB(); }
    b(allowed ? 0 : 2);
}
void fetch(u64 a, Word raw, Word tagged) {
    ar(a); memoryAR(); memoryR(raw); r(tagged);
}
void replay(const char *path) {
    config(); start();
    std::ifstream f(path);
    CHECK(f.good());
    char op;
    u64 a, base, pointer;
    unsigned length, ok;
    Word payload{0x12345678, 0x87654321, 0x01234567, 0xabcdef01};
    while (f >> op >> a) {
        if (op == 'N') { CHECK(reg(24) == a && reg(4) == 1); break; }
        ++vectorNo;
        if (op == 'F') {
            CHECK(f >> base >> length >> pointer);
            unsigned n = a < TX ? 0 : length;
            fetch(a, desc(base, n), desc(pointer, n));
        } else if (op == 'D') {
            sendWrite(a, a < TX ? rxdd : txdd);
        } else {
            CHECK(f >> ok);
            int lane = 1 << (a % 16);
            if (op == 'W') sendWrite(a, payload, ok, 0, lane);
            else {
                CHECK(op == 'R');
                ar(a, 0);
                if (ok) { memoryAR(); memoryR(payload); }
                r(ok ? laneWord(payload, lane) : Word{}, true, ok ? 0 : 2);
            }
        }
    }
    CHECK(op == 'N' && vectorNo == 12288);
    std::cout << "PASS oracle replay: " << vectorNo << " transactions, " << a << " denials\n";
}

// Consume the exact bytes emitted by the ARM64 scalar datapath.
void replayPMD(const char* path) {
    std::ifstream ring(path, std::ios::binary);
    CHECK(ring.good());
    config(64); start();
    const unsigned lengths[] = {64,512,1500};
    for (unsigned slot=0; slot<32; ++slot) {
        unsigned length = lengths[slot%3];
        Word rx, tx;
        CHECK(ring.read(reinterpret_cast<char*>(rx.data()), 16));
        CHECK(ring.read(reinterpret_cast<char*>(tx.data()), 16));
        u64 rxBase = (u64(rx[1]) << 32) | rx[0], txBase = (u64(tx[1]) << 32) | tx[0];
        CHECK(rxBase && txBase && rxBase <= MASK && txBase <= MASK);
        u64 rp = (slot + 1)*TAG + rxBase, tp = (slot + 513)*TAG + txBase;
        fetch(RX + slot*16, rx, desc(rp));
        Word expected = desc(tp, length);
        if (slot != 31) expected[2] &= ~0x08000000u;
        fetch(TX + slot*16, tx, expected);
        sendWrite(rp, {slot,1,2,3});
        ar(tp + length-1, 0); memoryAR(); memoryR({}); r({});
        ar(tp + length, 0); r({},true,2);
        Word ones{~0u,~0u,~0u,~0u};
        u64 tailBeat = (tp + length - 1) & ~15ull;
        unsigned rem = (txBase + length) % 16;
        ar(tailBeat, 4, 1); memoryAR(); memoryR(ones);
        r(laneWord(ones, rem ? (1u << rem) - 1 : 0xffffu));
        ar(tailBeat + 16, 4, 1); r({}, true, 2);
        sendWrite(RX + slot*16, {0,0,3,length});
        sendWrite(rp, {}, false);
    }
    sendWrite(TX + 31*16, txdd);
    ring.seekg(0);
    for (unsigned slot=0; slot<32; ++slot) {
        Word rx, tx;
        CHECK(ring.read(reinterpret_cast<char*>(rx.data()), 16));
        CHECK(ring.read(reinterpret_cast<char*>(tx.data()), 16));
        ar((slot+513)*TAG + (u64(tx[1])<<32) + tx[0]); r({},true,2);
    }
    CHECK(ring.peek() == EOF && reg(4) == 1 && reg(24) == 128);
    clear();
    std::cout << "PASS ARM64 PMD to RTL: 64, 512, 1500 bytes, RX and TX\n";
}

// Exercise the same wrapper as the platform, without resetting between modes.
void comparePaths() {
    constexpr unsigned status=0x20, magic=0x41420000;
    config();
    CHECK(reg(status)==magic);
    mmio(status, 1, 2);
    mmio(0, magic+1, 2, 7);
    mmio(0, magic+1);
    CHECK(reg(4)==1 && reg(status)==magic+1);
    mmio(0, 1, 2);
    mmio(0, magic+1, 2);
    // Direct AR, backpressure and unmodified descriptor data.
    U(arid)=5; U(araddr)=TX; U(arsize)=4; U(arlen)=0; U(arburst)=1;
    U(arvalid)=1; expectAR=true;
    tick(3); CHECK(M(arvalid) && M(arid)==5 && M(araddr)==TX && !U(arready));
    M(arready)=1; eval(); CHECK(U(arready)); tick();
    U(arvalid)=M(arready)=0; expectAR=false;
    auto raw=desc(TBASE,64);
    std::copy(raw.begin(),raw.end(),&M(rdata)[0]);
    M(rid)=5; M(rvalid)=M(rlast)=1; M(rresp)=0; tick(3);
    CHECK(!M(rready) && U(rvalid) && U(rlast) && U(rid)==5);
    CHECK(std::equal(raw.begin(),raw.end(),&U(rdata)[0]));
    U(rready)=1; eval(); CHECK(M(rready)); tick();
    U(rready)=M(rvalid)=0;
    // W preceding AW, partial burst during STOP; retain bypass through B.
    expectW=true; M(wready)=1;
    w({1,2,3,4},0xff00,false);
    CHECK(M(wdata)[0]==1 && M(wstrb)==0xff00 && !M(wlast));
    expectW=false; M(wready)=0;
    mmio(0,2); CHECK(reg(4)==2 && reg(status)==magic+3);
    mmio(0,4,2);
    expectW=true; M(wready)=1; w({5,6,7,8}); M(wready)=0; expectW=false;
    CHECK(reg(4)==2);
    M(awready)=1; expectAW=true; aw(BASE,4,2,9);
    CHECK(M(awaddr)==BASE && M(awlen)==1 && M(awid)==9);
    M(awready)=0; expectAW=false; tick(3);
    CHECK(reg(4)==2 && reg(status)==magic+7);
    M(bid)=9; M(bvalid)=1; M(bresp)=0; tick(3);
    CHECK(U(bvalid) && U(bid)==9 && !M(bready));
    U(bready)=1; eval(); CHECK(M(bready)); tick(); M(bvalid)=U(bready)=0;
    tick(2); CHECK(reg(4)==3 && reg(status)==magic+6);
    mmio(0,4); CHECK(reg(status)==magic);
    // Next run must be checked, with the same setup and no device reset.
    for (unsigned i=0; i<6; ++i) {
        unsigned f[]={DEVICE,unsigned(TX),0,8192,2,0};
        mmio(0x120+4*i,f[i]);
    }
    start(); mmio(0,magic+1,2);
    fetch(TX,raw,desc(TP,64));
    ar(TP); memoryAR(); memoryR({}); r({});
    sendWrite(TX,txdd);
    CHECK(reg(status)==magic+0x58);
    ar(TBASE); r({},true,2);
    CHECK(reg(24)==1 && reg(status)==magic+0xd8);
    clear();
    config(); mmio(0,magic+1);
    expectAR=true; M(arready)=1; ar(BASE); M(arready)=0; expectAR=false;
    mmio(0,2); CHECK(reg(4)==2);
    M(rvalid)=1; M(rlast)=1; M(rid)=7; M(rresp)=2;
    tick(2); CHECK(U(rvalid) && U(rresp)==2 && !M(rready));
    U(rready)=1; tick(); M(rvalid)=U(rready)=0; M(rresp)=0; tick(2);
    CHECK(reg(4)==3 && reg(status)==magic+0x82);
    mmio(0,4); CHECK(reg(status)==magic);
    std::cout << "PASS Native / checked AXI, path activity, mode lock, W-before-AW, STOP through delayed R and B\n";
}

// Both modes receive identical original descriptors and payloads. The DMA
// addresses used by the mock device come from the returned descriptor.
void pairedTraffic() {
    constexpr unsigned magic=0x41420000;
    for (bool native : {false,true}) {
        config(64);
        mmio(0,native ? magic+1 : 1);
        CHECK(reg(4)==1 && reg(0x20)==magic+native);
        auto read=[&](u64 address, Word value) {
            if (native) {
                expectAR=true; M(arready)=1;
                ar(address); CHECK(M(araddr)==address && M(arid)==7);
                M(arready)=0; expectAR=false;
            } else {
                ar(address); memoryAR();
            }
            std::copy(value.begin(),value.end(),&M(rdata)[0]);
            M(rvalid)=M(rlast)=1; M(rid)=7; M(rresp)=0;
            U(rready)=1;
            bool sent=false;
            Word result{};
            for (int t=0; ; ++t) {
                CHECK(t<32); eval();
                bool received=U(rvalid);
                if (received) {
                    CHECK(U(rid)==7 && U(rlast) && !U(rresp));
                    std::copy_n(&U(rdata)[0],4,result.begin());
                }
                sent |= M(rready) && M(rvalid);
                tick();
                if (sent) M(rvalid)=0;
                if (received) break;
            }
            CHECK(sent);
            U(rready)=0;
            return result;
        };
        auto write=[&](u64 address, Word value) {
            if (!native) { sendWrite(address,value); return; }
            expectAW=true; M(awready)=1; aw(address);
            CHECK(M(awaddr)==address && M(awid)==3);
            M(awready)=0; expectAW=false;
            expectW=true; M(wready)=1; w(value);
            CHECK(M(wstrb)==65535 && M(wlast));
            CHECK(std::equal(value.begin(),value.end(),&M(wdata)[0]));
            M(wready)=0; expectW=false;
            M(bid)=3; M(bvalid)=U(bready)=1; M(bresp)=0;
            eval(); CHECK(M(bready) && U(bvalid) && U(bid)==3 && !U(bresp));
            tick(); M(bvalid)=U(bready)=0;
        };
        auto rx=read(RX,desc(BASE)), tx=read(TX,desc(TBASE,64));
        CHECK(rx==desc(native?BASE:RP) && tx==desc(native?TBASE:TP,64));
        auto pointer=[](Word w){ return (u64(w[1])<<32) | w[0]; };
        for (unsigned i=0;i<4;++i) {
            Word payload={i,2,3,4};
            write(pointer(rx)+i*16,payload);
            CHECK(read(pointer(tx)+i*16,payload)==payload);
        }
        write(RX,rxdd); write(TX,txdd);
        CHECK(reg(0x20)==magic+(native?0x07:0x78) && reg(24)==0 && reg(4)==1);
        clear();
    }
    std::cout << "PASS identical RX/TX descriptor and 64-byte traffic in Native and checked modes\n";
}

void tests();
int main(int argc, char** argv) {
    Verilated::commandArgs(argc, argv);
    CHECK(argc == 2 || argc == 3);
    // Trusted AXI contract violations must trip their exact RTL assertion.
    if (std::string(argv[1]) == "--contract") {
        CHECK(argc==3);
        config(); start();
        std::string kind=argv[2];
        if (kind=="wlast") { aw(RX,4,2); w(rxdd); }
        else if (kind=="bid") {
            fetch(RX,desc(BASE),desc(RP)); aw(RP); w({}); forward({{}});
            U(awid)=4; memoryB();
        } else {
            ar(RX,4,kind=="early" ? 2 : 1); memoryAR();
            if (kind=="rid") U(arid)=6;
            memoryR(desc(BASE),kind!="late");
        }
        tick(16);
        return 0;
    }
    comparePaths();
    pairedTraffic();
    tests();
    replay(argv[1]);
    if (argc == 3) replayPMD(argv[2]);
    dut.final();
    std::cout << "PASS offloading AXI, cycles=" << cycles << std::endl;
}
#include "cases.h"
