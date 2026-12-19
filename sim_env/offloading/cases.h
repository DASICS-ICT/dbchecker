// Check every outgoing WSTRB byte against the original byte addresses.
// AW is held off until the last W, with periodic backpressure on W.
void clippedWrite(u64 address, u64 base, unsigned size, unsigned beats, unsigned strobe=0xffff) {
    const unsigned width=1u<<size;
    const u64 start=address & ~(u64(width)-1);
    CHECK(start+beats*width>base && address<base+2048);
    auto mask=[&](unsigned i, bool clip) {
        unsigned result=0;
        for (u64 a=start+i*width; a<start+(i+1)*width; ++a)
            if (a>=address && (!clip || (a>=base && a<base+2048)))
                result |= strobe & (1u<<(a%16));
        return result;
    };
    aw(address,size,beats);
    expectAW=expectW=true;
    unsigned in=0, out=0;
    bool held=false;
    for (unsigned t=0; out<beats; ++t) {
        CHECK(t<2000);
        U(wvalid)=in<beats;
        U(wlast)=in+1==beats;
        U(wstrb)=mask(in,false);
        for (unsigned i=0;i<4;++i) U(wdata)[i]=0x12340000+4*in+i;
        M(wready)=t%9>=4;
        eval();
        if (U(wvalid) && U(wready)) ++in;
        CHECK(!held || M(wvalid));
        held=M(wvalid) && !M(wready);
        if (M(wvalid)) {
            CHECK(M(awvalid) && M(awaddr)==(address&MASK));
            CHECK(M(wlast)==(out+1==beats) && M(wstrb)==mask(out,true));
            for (unsigned i=0;i<4;++i) CHECK(M(wdata)[i]==0x12340000+4*out+i);
            if (M(wready)) ++out;
        }
        tick();
    }
    CHECK(in==beats);
    U(wvalid)=M(wready)=0;
    expectW=false;
    forward({}); memoryB(); b();
}

// Drive both sides concurrently. Hold AWREADY low until WLAST and check
// stalled payloads against the expected beat on every cycle.
void streamWrite(const std::vector<Word>& words, unsigned valid, bool stall = false) {
    const unsigned n = words.size();
    const bool ring = U(awaddr) >= RX && U(awaddr) < TX+8192;
    unsigned prior = 0;
    unsigned in = 0, out = 0;
    bool held = false;
    expectAW = expectW = true;
    for (unsigned t=0; out<n; ++t) {
        CHECK(t < 2000);
        U(wvalid) = in<n;
        U(wlast) = in+1==n;
        U(wstrb) = 65535;
        if (in<n) std::copy(words[in].begin(),words[in].end(),&U(wdata)[0]);
        M(wready) = !stall || (t%11 > 4);
        eval();
        if (U(wvalid) && U(wready)) ++in;
        CHECK(!held || M(wvalid));
        held = M(wvalid) && !M(wready);
        if (M(wvalid)) {
            CHECK(M(awvalid) && M(awaddr)==(U(awaddr)&MASK));
            CHECK(M(wlast)==(out+1==n) && M(wstrb)==(out<valid ? 65535 : 0));
            Word expected = out<valid ? words[out] : Word{};
            CHECK(std::equal(expected.begin(),expected.end(),&M(wdata)[0]));
            if (!out && n>4) CHECK(in<n);
            if (M(wready)) {
                if (!stall && out) CHECK(t-prior==(ring ? 4 : 1));
                prior=t;
                ++out;
            }
        } else if (!stall && !ring) CHECK(!out);
        tick();
    }
    U(wvalid) = M(wready) = 0;
    CHECK(in==n);
    expectW = false;
    forward({});
}

void streamRead(const std::vector<Word>& raw, const std::vector<Word>& expected) {
    const unsigned n=raw.size();
    unsigned in=0, out=0;
    bool held=false, throttled=false;
    CHECK(n==expected.size());
    for (unsigned t=0; out<n; ++t) {
        CHECK(t<2000);
        U(rready) = t>10 && t%7!=0;
        M(rvalid) = in<n;
        M(rlast) = in+1==n;
        M(rid) = U(arid); M(rresp) = 0;
        if (in<n) std::copy(raw[in].begin(),raw[in].end(),&M(rdata)[0]);
        eval();
        if (M(rvalid) && !M(rready)) throttled=true;
        if (M(rvalid) && M(rready)) ++in;
        CHECK(!held || U(rvalid));
        held = U(rvalid) && !U(rready);
        if (U(rvalid)) {
            CHECK(U(rid)==U(arid) && U(rresp)==0 && U(rlast)==(out+1==n));
            CHECK(std::equal(expected[out].begin(),expected[out].end(),&U(rdata)[0]));
            if (U(rready)) ++out;
        }
        tick();
    }
    U(rready)=M(rvalid)=0;
    CHECK(in==n && (n<8 || throttled));
}

// Independent checks on the observable ordering of the AXI channels.
void tests() {
#ifdef PMD_ABI
    reset();
    const offloading_io io{
        nullptr,
        [](void*, unsigned off) { return reg(off); },
        [](void*, unsigned off, unsigned val) { mmio(off, val); },
        []() { tick(); }, [](unsigned) { tick(); }
    };
    offloading_ring rx{RX,512,2048}, tx{TX,512,0};
    CHECK(offloading_program(&io, DEVICE, nullptr, nullptr) == -EINVAL);
    CHECK(offloading_program(&io, DEVICE, &rx, &tx) == 0);
    CHECK(offloading_program(&io, DEVICE, &rx, &tx) == -EBUSY);
    fetch(RX, desc(BASE), desc(RP));
    sendWrite(RP, {13,12,11,10});
    sendWrite(RX, rxdd);
    fetch(TX, desc(TBASE,64), desc(TP,64));
    ar(TP); memoryAR(); memoryR({3,4,5,6}); r({3,4,5,6});
    sendWrite(TX, txdd);
    CHECK(reg(24) == 0);
    // Both rings advance without control-plane intervention.
    fetch(TX+16, desc(TBASE,64), desc(TP+TAG,64));
    for (unsigned i = 0; i < 4; ++i) {
        u64 addr=RX+16*(i+1), ptr=RP+TAG*(i+1)+i*4096;
        fetch(addr, desc(BASE+i*4096), desc(ptr));
        sendWrite(ptr, {i,0,0,0});
        sendWrite(addr, rxdd);
        sendWrite(ptr, {}, false);
        ar(TP+TAG); memoryAR(); memoryR({i,1,2,3}); r({i,1,2,3});
    }
    CHECK(reg(OFF_DENIED) == 4 && reg(OFF_STATE) == OFF_RUN);
    // Port shutdown also clears unused descriptors that never receive DD.
    fetch(RX+80, desc(BASE), desc(RP+5*TAG));
    CHECK(offloading_halt(&io) == 0);
    sendWrite(RP, {}, false);
    ar(TP); r({}, true, 2);
    CHECK(reg(OFF_DENIED) == 4 && reg(OFF_STATE) == OFF_HALTED);
    CHECK(offloading_command(&io, 4, OFF_IDLE) == 0);
    CHECK(offloading_program(&io, DEVICE, &rx, nullptr) == 0);
    sendWrite(RP, {}, false);
    CHECK(reg(OFF_DENIED) == 1);
    std::cout << "PASS per-slot DD reuse in RUN and port stop without DD\n";
    sendWrite(RX, rxdd, false); fault(3);
    CHECK(offloading_halt(&io) == 0);
    CHECK(offloading_command(&io, 4, OFF_IDLE) == 0);
    std::cout << "PASS PMD MMIO start, RX, TX, halt, fault recovery\n";
#endif
    config(512, false);
    sendWrite(RP, {}, false);
    CHECK(reg(24) == 0);
    mmio(4, 1, 2);
    mmio(0x104, 0, 2, 7);
    mmio(0x101, 0, 2);
    mmio(0, 3, 2);
    reg(0, 2); reg(0x11c, 2);
    start();
    mmio(0x104, 0x500000, 2);
    CHECK(reg(0x104) == RX);
    sendWrite(RP, {}, false);
    fetch(RX, desc(BASE), desc(RP));
    aw(RP, 4, 4);
    streamWrite({{0,2,3,4},{1,2,3,4},{2,2,3,4},{3,2,3,4}},4);
    tick(10); memoryB(); b();
    sendWrite(RX, rxdd);
    sendWrite(RP, {}, false);
    CHECK(reg(24) == 2 && reg(4) == 1);
    clear();
    std::cout << "PASS RX smoke, register restrictions and drain\n";

    config(); start();
    fetch(RX, desc(BASE), desc(RP));
    sendWrite(RP + 2047, {}, true, 0, 0x8000);
    sendWrite(RP + 2047, {}, false, 0, 0x8000, 19);
    sendWrite(RP + 2048, {}, false);
    sendWrite(BASE, {}, false);
    sendWrite(RP + TAG, {}, false);
    sendWrite(1025 * TAG + BASE, {}, false);
    ar(RP, 4, 4);
    for (int i = 0; i < 4; ++i) r({}, i == 3, 2);
    sendWrite(RX, rxdd);
    fetch(TX, desc(TBASE,64), desc(TP,64));
    ar(TP, 4, 4); memoryAR();
    streamRead(std::vector<Word>(4,{1,2,3,4}),std::vector<Word>(4,{1,2,3,4}));
    ar(TP + 63, 0, 2); r({}, false, 2); r({}, true, 2);
    ar(TP, 4, 1, 23); r({}, true, 2);
    sendWrite(TP, {}, false);
    sendWrite(TX, txdd);
    ar(TP); r({}, true, 2);
    CHECK(reg(24) == 10 && reg(4) == 1);
    std::cout << "PASS tagged DMA, source, direction, bounds and RLAST\n";

    // The same burst can contain both wholly masked beats and a
    // partially covered beat. Exercise every alignment and beat width.
    config(); start();
    for (unsigned delta=0; delta<16; ++delta) {
        const u64 ptr=RP+TAG*delta;
        fetch(RX+16*delta,desc(BASE+delta),desc(ptr+delta));
        for (unsigned size=0; size<=4; ++size) {
            unsigned count=64>>size;
            clippedWrite(ptr-17,ptr+delta,size,count);
            clippedWrite(ptr+2021,ptr+delta,size,count,0xa5c3);
        }
        sendWrite(RX+16*delta,rxdd);
    }
    // A buffer spanning two pages is still one grant.
    u64 ptr=RP+16*TAG;
    fetch(RX+16*16,desc(BASE+3000),desc(ptr+3000));
    clippedWrite(ptr+3904,ptr+3000,4,4);
    clippedWrite(ptr+3984,ptr+3000,4,8);
    sendWrite(RX+16*16,rxdd);
    ptr+=TAG;
    fetch(RX+17*16, desc(BASE+3), desc(ptr+3));
    for (unsigned strobe : {0x4008,0x4004,0x0007}) clippedWrite(ptr,ptr+3,4,1,strobe);
    for (unsigned strobe : {0x5,0x9}) clippedWrite(ptr+2048,ptr+3,4,1,strobe);
    sendWrite(ptr+5, {}, true, 3, 0xa0);
    sendWrite(ptr+16, {}, true, 4, 0);
    sendWrite(ptr+2, {}, false, 0, 4);
    sendWrite(ptr+2051, {}, false, 0, 8);
    CHECK(reg(24)==2 && reg(4)==1);
    std::cout << "PASS RX WSTRB permissions, 16 offsets x 5 widths x 2 edges, sparse masks and split pages\n";
    fetch(TX, desc(TBASE+7,12), desc(TP+7,12));
    ar(TP+7,3,2); memoryAR();
    Word ones{~0u,~0u,~0u,~0u};
    memoryR(ones,false); memoryR(ones);
    r(laneWord(ones,0x80),false); r(laneWord(ones,0xff00));
    ar(TP+7,3,3); memoryAR();
    streamRead({ones,ones,ones}, {laneWord(ones,0x80),laneWord(ones,0xff00),laneWord(ones,7)});
    ar(TP,4,2); memoryAR();
    memoryR(ones,false); memoryR(ones);
    r(laneWord(ones,0xff80),false); r(laneWord(ones,0x0007));
    ar(TP+7,3,4); r({},false,2); r({},false,2); r({},false,2); r({},true,2);
    ar(TP-16,4,1); r({},true,2);
    sendWrite(TX, txdd);
    u64 pbase = 0x107339a80ull, ptp = 514 * TAG + pbase;
    fetch(TX+16, desc(pbase,1500), desc(ptp,1500));
    for (auto [off, beats] : std::array<std::pair<u64,int>,4>{{{0,32},{512,32},{1024,24},{1408,6}}}) {
        ar(ptp + off, 4, beats); memoryAR();
        std::vector<Word> expected(beats,ones);
        if (off==1408) expected.back()=laneWord(ones,0x0fff);
        streamRead(std::vector<Word>(beats,ones),expected);
    }
    ar(ptp + 1408, 4, 7);
    for (int i = 0; i < 7; ++i) r({}, i == 6, 2);
    ar(ptp + 1500, 2, 1); r({}, true, 2);
    CHECK(reg(24) == 6 && reg(4) == 1);
    std::cout << "PASS RX AW overlap, sparse WSTRB and beat-expanded TX read masking\n";

    // Cycles from the accepted input to first output valid, excluding
    // channel stalls. Occupancy must not add grant latency.
    config(); start();
    ar(RX); memoryAR(); memoryR(desc(BASE));
    auto t0 = cycles;
    WAIT(U(rvalid)); auto first = cycles - t0;
    r(desc(RP));
    ar(TX); memoryAR(); memoryR(desc(TBASE,64));
    t0 = cycles;
    WAIT(U(rvalid)); auto second = cycles - t0;
    CHECK(first == second && first == 3);
    r(desc(TP,64));
    ar(TP); t0 = cycles; expectAR = true;
    WAIT(M(arvalid)); auto read = cycles - t0;
    memoryAR(); memoryR({}); r({});
    aw(RP); w({}); t0 = cycles; expectAW = expectW = true;
    WAIT(M(awvalid) && M(wvalid)); auto write = cycles - t0;
    forward({{}}); memoryB(); b();
    std::cout << "LATENCY cycles after handshake: first grant=" << first
              << " second grant=" << second << " TX read=" << read
              << " RX write=" << write << std::endl;

    for (int n : {64,128,256,512}) {
        config(n, true, true, 1); start();
        u64 rr = RX + (1ull << 32) + 16*(n-1);
        u64 p = BASE + n*TAG;
        for (int i=0; i<n-1; ++i) {
            auto address=RX+(1ull<<32)+16*i;
            fetch(address,desc(BASE),desc(RP+TAG*i));
            sendWrite(address,rxdd);
        }
        fetch(rr, desc(BASE), desc(p));
        sendWrite(p, {});
        sendWrite(p+TAG, {}, false);
        sendWrite(rr, rxdd);
        clear();
    }
    config(); mmio(0x124, RX); mmio(0, 1); fault(1); clear();
    config(); mmio(0x114, 2); mmio(0, 1); fault(1); clear();
    config(); mmio(0x108, 0x10000); mmio(0, 1); fault(1); clear();
    config(); start();
    ar(RX+TAG); r({}, true, 2); fault(4); clear();
    config(); start();
    ar(RX, 4, 1, 17); r({}, true, 2); fault(4);
    std::cout << "PASS ring depth, high IOVA, swapped groups and faults\n";

    config(64); start();
    ar(RX, 3, 2); memoryAR();
    memoryR(desc(BASE), false);
    tick(3); CHECK(!U(rvalid));
    sendWrite(RP, {}, false);
    memoryR({0xffff,0xffff,0,0});
    r(desc(RP), false); r({});
    aw(RX,3,2); w({},0xff,false); w(rxdd,0xff00);
    expectAW = expectW = true;
    WAIT(M(awvalid) && M(wvalid)); CHECK(M(awaddr) == RX);
    M(awready) = 1; tick(); M(awready) = 0; expectAW = false;
    CHECK(!M(wlast) && M(wstrb) == 0xff);
    M(wready) = 1; tick();
    CHECK(M(wlast) && M(wstrb) == 0xff00 && M(wdata)[2] == 3);
    tick(); M(wready) = 0; expectW = false;
    for (unsigned i=1;i<64;++i) fetch(RX+i*16,desc(BASE),desc(RP+i*TAG));
    for (unsigned i : {1u,32u}) {
        unsigned n = i==1 ? 31 : 32;
        aw(RX+i*16,4,n);
        streamWrite(std::vector<Word>(n,rxdd),n,true);
    }
    fetch(RX,desc(BASE+4096),desc(RP+4096));
    for (int i=0;i<3;++i) { memoryB(); b(); }
    sendWrite(RP, {}, false); sendWrite(RP+4096, {});
    std::cout << "PASS split descriptors, W strobes, delayed B and reuse\n";

    config(); start();
    ar(RX, 4, 2); memoryAR();
    memoryR(desc(BASE), false); memoryR(desc(TX));
    r(desc(RP),false); r({},true,2); fault(6);
    CHECK(reg(12) == 1 && reg(16) == TX);

    // A pending write response guards its slot, not every alias of its bytes.
    config(); start();
    ar(TX,4,2); memoryAR();
    memoryR(desc(TBASE,64),false); memoryR(desc(TBASE,64));
    r(desc(TP,64),false); r(desc(TP+TAG,64));
    ar(TP); memoryAR(); memoryR({}); r({});
    aw(TX); w(txdd); forward({txdd});
    fetch(TX+32,desc(TBASE,128),desc(TP+2*TAG,128));
    ar(TP); r({},true,2);
    memoryB(); b();
    ar(TP); r({},true,2);
    ar(TP+TAG); memoryAR(); memoryR({}); r({});
    ar(TP+TAG+64); r({},true,2);
    ar(TP+2*TAG+64); memoryAR(); memoryR({}); r({});
    CHECK(reg(24) == 3 && reg(4) == 1);
    std::cout << "PASS shared TX mappings, separate bounds and independent retirement\n";

    for (unsigned n : {2u,8u,32u}) {
        config(); start();
        ar(RX,4,n); memoryAR();
        const auto startCycle = cycles;
        U(rready) = 1;
        unsigned received = 0;
        for (unsigned t = 0; t < n+4; ++t) {
            M(rvalid) = t < n;
            M(rlast) = t+1 == n;
            M(rid) = U(arid); M(rresp) = 0;
            auto raw = desc(BASE+1024*t);
            std::copy(raw.begin(),raw.end(),&M(rdata)[0]);
            eval();
            if (t < n) CHECK(M(rready));
            CHECK(bool(U(rvalid)) == (t >= 4));
            if (U(rvalid)) {
                auto expected = desc(RP+(TAG+1024)*received);
                CHECK(std::equal(expected.begin(),expected.end(),&U(rdata)[0]));
                CHECK(U(rresp)==0 && U(rlast)==(received+1==n));
                ++received;
            }
            tick();
        }
        U(rready) = 0;
        CHECK(received == n && cycles - startCycle == n+4);
        std::cout << "STREAM batch=" << n << " cycles=" << cycles-startCycle << std::endl;
    }
    config(); start();
    ar(RX, 4, 32); memoryAR();
    std::vector<Word> rawBatch, taggedBatch;
    for (int i=0; i<32; ++i) {
        rawBatch.push_back(desc(BASE+2048*i));
        taggedBatch.push_back(desc(RP+(TAG+2048)*i));
    }
    streamRead(rawBatch,taggedBatch);
    sendWrite(RP, {});
    aw(RP,4,32);
    streamWrite(rawBatch,32,true); memoryB(); b();
    aw(RX,4,32);
    streamWrite(std::vector<Word>(32,rxdd),32); memoryB(); b();
    sendWrite(RP, {}, false);
    sendWrite(RP+31*(TAG+2048), {}, false);
    CHECK(reg(24) == 2);
    std::cout << "PASS prefix commit and 32-slot completion\n";

    // Align descriptor R and DD W at the input so both commit together.
    for (bool tx : {false,true}) {
        config(64); start();
        unsigned n=tx ? 32 : 1;
        u64 base=tx ? TX : RX, ptr=tx ? TP : RP;
        Word raw=desc(BASE,tx ? 64 : 0), dd=tx ? txdd : rxdd;
        for (unsigned i=0;i<n;++i)
            fetch(base+16*i,raw,desc(BASE+TAG*(1+512*tx+i),tx?64:0));
        ar(base+16*n); memoryAR();
        aw(base+16*(n-1)); tick(5);
        std::copy(dd.begin(),dd.end(),&U(wdata)[0]);
        U(wstrb)=65535; U(wlast)=U(wvalid)=1;
        CHECK(U(wready) && M(rready));
        memoryR(raw); U(wvalid)=0;
        tick(2);
        CHECK((dut.debug_if_ctrl[0] & (1u<<24)) && (dut.debug_if_ctrl[1] & (1u<<14)));
        expectAW=expectW=true;
        r(desc(BASE+TAG*(1+512*tx+n),tx?64:0));
        forward({dd}); memoryB(); b();
        if (tx) {
            ar(513*TAG+BASE); r({},true,2);
            ar((513+n)*TAG+BASE); memoryAR(); memoryR({}); r({});
        } else {
            sendWrite(ptr,{},false); sendWrite(ptr+TAG,{});
        }
        sendWrite(base+16*n,dd);
        CHECK(reg(4)==1 && reg(24)==1);
    }
    std::cout << "PASS concurrent publish and DD commit on both rings\n";

    // A stalled AR is irrevocable. Later reads outside the frozen prefix
    // may issue but do not extend the snapshot. No DD while R is stalled.
    config(64); start();
    for (unsigned i=0;i<3;++i) fetch(TX+16*i,desc(TBASE,64),desc(TP+i*TAG,64));
    ar(TP); expectAR=true; WAIT(M(arvalid));
    aw(TX,4,2); w(txdd,65535,false); tick(10);
    memoryAR();
    ar(TP+2*TAG); memoryAR();
    memoryR({1,2,3,4}); tick(6); r({1,2,3,4});
    expectAW=expectW=true;
    WAIT(M(wvalid)); CHECK(!M(wlast) && M(wstrb)==65535);
    ar(TP+TAG); tick(12); // second DD is still waiting for W
    w(txdd);
    tick(6);
    CHECK(!U(wready) && !U(awready));
    M(wready)=1; eval(); CHECK(!U(wready) && !(dut.debug_if_ctrl[0] & (1u<<24)));
    tick(); M(wready)=0;
    CHECK(!M(wvalid) && (dut.debug_if_ctrl[0] & (1u<<24)));
    forward({txdd}); memoryB(); b();
    memoryR({5,6,7,8}); r({5,6,7,8}); r({},true,2);
    CHECK(reg(4)==1 && reg(24)==1);
    std::cout << "PASS blocked AR, multi-slot freeze, newer reads and registered WREADY\n";

    // Two notifications with different spans, both responses delayed.
    config(64); start();
    for (unsigned i=0; i<41; ++i) fetch(TX+16*i,desc(TBASE,64),desc(TP+i*TAG,64));
    aw(TX+31*16); w(txdd); forward({txdd});
    aw(TX+39*16); w(txdd); forward({txdd});
    for (unsigned i=0; i<40; ++i) { ar(TP+i*TAG); r({},true,2); }
    ar(TP+40*TAG); memoryAR(); memoryR({}); r({});
    memoryB(); b(); memoryB(); b();
    sendWrite(TX+40*16,txdd);
    CHECK(reg(24)==40 && reg(4)==1);
    std::cout << "PASS TX 32+8 notifications before either B, next head survives both responses\n";

    // Force the first valid slot to reach memory before the invalid one.
    // A bad suffix cannot assert any write enable or undo the first DD.
    for (bool tx : {false,true}) {
        config(); start();
        auto base=tx ? TX : RX;
        auto dd=tx ? txdd : rxdd;
        for (unsigned i=0; i<3; ++i)
            fetch(base+16*i, desc(BASE,tx?64:0), desc(BASE+TAG*(1+i+512*tx),tx?64:0));
        aw(base,4,3);
        w(dd,65535,false);
        expectAW=expectW=true;
        WAIT(M(awvalid) && M(wvalid));
        CHECK(M(awaddr)==base && M(awlen)==2 && M(wstrb)==65535 && !M(wlast));
        CHECK(std::equal(dd.begin(),dd.end(),&M(wdata)[0]));
        M(awready)=M(wready)=1; tick();
        M(awready)=M(wready)=0; expectAW=false;
        w({9,8,0,0},65535,false); w(dd);
        for (int i=0;i<2;++i) {
            WAIT(M(wvalid)); tick(4);
            CHECK(M(wvalid) && M(wstrb)==0 && M(wlast)==i);
            for (int lane=0;lane<4;++lane) CHECK(M(wdata)[lane]==0);
            M(wready)=1; tick(); M(wready)=0;
        }
        expectW=false; memoryB(); b(2); fault(3);
        CHECK(reg(0x20)&64);
        clear();
    }
    config(); start();
    fetch(RX,desc(BASE),desc(RP));
    aw(RX,3,2); w({},0xfe,false); w(rxdd,0xff00); b(2); fault(4);
    CHECK(!(reg(0x20)&64));
    std::cout << "PASS committed DD prefix, zero-strobe suffix, invalid first split DD suppressed\n";

    for (unsigned used : {30u,31u,32u,63u}) {
        config(64); start();
        for (unsigned i=0;i<used;++i) fetch(RX+i*16,desc(BASE),desc(RP+i*TAG));
        ar(RX+31*16,4,32);
        if (used!=31) {
            for (unsigned k=0; k<32; ++k) r({},k==31,2);
            fault(3); CHECK(reg(12)==31);
        } else {
            memoryAR();
            std::vector<Word> tagged;
            for (unsigned k=31;k<=62;++k) tagged.push_back(desc(RP+k*TAG));
            streamRead(std::vector<Word>(32,desc(BASE)),tagged);
            CHECK(reg(4)==1);
        }
    }
    std::cout << "PASS contiguous ring fetch, duplicate and skipped slot faults\n";

    // AW admission does not depend on W arriving. Exercise a full-rate
    // packet and then the maximum AXI beat count on a narrow transfer.
    config(); start();
    fetch(RX,desc(BASE),desc(RP));
    aw(RP,4,32); expectAW=true;
    WAIT(M(awvalid)); CHECK(!M(wvalid));
    streamWrite(rawBatch,32); memoryB(); b();
    aw(RP,0,256); expectAW=true; WAIT(M(awvalid));
    M(awready)=1; tick(); M(awready)=0; expectAW=false;
    expectW=true; M(wready)=1;
    for (unsigned i=0; i<256; ++i) {
        w({i,0,0,0},1u<<(i%16),i==255);
        if (i) CHECK(M(wvalid) && M(wstrb)==(1u<<((i-1)%16)) && !M(wlast));
    }
    tick(); CHECK(M(wvalid) && M(wlast) && M(wstrb)==0x8000);
    tick(); M(wready)=0; expectW=false;
    memoryB(); b();
    clippedWrite(RP+2040,RP,4,2);
    aw(RP+2048,4,2); w({},0xff00,false); w({},0); b(2);
    CHECK(reg(24)==1 && reg(4)==1);
    std::cout << "PASS AW before W, RX 32 full beats without bubbles, 256 narrow beats, disjoint write denied\n";

    config(); start();
    fetch(RX,desc(BASE),desc(RP));
    w({7,8,9,10}); mmio(0,2); CHECK(reg(4)==2);
    aw(RP); forward({{7,8,9,10}}); CHECK(reg(4)==2);
    memoryB(); CHECK(reg(4)==2); b(); tick(2); CHECK(reg(4)==3);
    mmio(0,4);
    config(); w({}); mmio(0,0x41420001,2); CHECK(reg(4)==0);
    aw(BASE); b(2); CHECK(reg(0x20)==0x41420080);
    std::cout << "PASS checked STOP with partial write and Native entry blocked while busy\n";

    config(); start();
    fetch(TX,desc(TBASE,64),desc(TP,64));
    ar(TP,4,33);
    for (int i=0;i<33;++i) r({},i==32,2);
    fetch(RX,desc(BASE),desc(RP));
    aw(RP,4,33);
    for (int i=0;i<33;++i) w({},65535,i==32);
    b(2); CHECK(reg(24)==2 && reg(4)==1);
    // RX and TX descriptor activity must not serialize unrelated TX reads.
    aw(RX); ar(TP); memoryAR(); memoryR({}); r({});
    w(rxdd); forward({rxdd}); memoryB(); b();
    ar(TP,4,2); memoryAR(); memoryR({},false,2); memoryR({});
    r({},false,2); r({},true,2); fault(5); clear();
    std::cout << "PASS oversized data bursts denied, TX concurrent with RX DD, data RRESP fault\n";

    auto slotLatency = [&](unsigned slot) {
        ar(TX+slot*16); memoryAR(); memoryR(desc(0x400000+slot*2048,64));
        auto begin = cycles;
        WAIT(U(rvalid));
        auto delay = cycles - begin;
        r(desc((513+slot)*TAG+0x400000+slot*2048,64));
        return delay;
    };
    config(); start();
    CHECK(slotLatency(0) == first);
    sendWrite(TX+511*16,txdd,false); fault(3); // beyond tail
    config(); start();
    fetch(RX,desc(BASE),desc(RP));
    fetch(TX,desc(TBASE,64),desc(TP,64));
    CHECK(slotLatency(1) == first);

    // Fill every physical row independently of the driver's one-empty-slot policy.
    config(); start();
    for (unsigned tx = 0; tx < 2; ++tx) {
        u64 base = tx ? 0x800000 : 0x400000;
        unsigned len = tx ? 64 : 0;
        for (int chunk = 0; chunk < 512; chunk += 32) {
            ar((tx ? TX : RX) + chunk*16,4,32);
            memoryAR();
            std::vector<Word> raw, tagged;
            for (int j = 0; j < 32; ++j) {
                u64 slot = chunk+j, tag = tx*512 + slot + 1;
                raw.push_back(desc(base + 2048*slot,len));
                tagged.push_back(desc(tag*TAG + base + 2048*slot,len));
            }
            streamRead(raw,tagged);
        }
    }
    for (unsigned slot = 0; slot < 512; ++slot) {
        sendWrite((slot+1)*TAG + 0x400000 + slot*2048, {slot,0,0,0});
        ar((slot+513)*TAG + 0x800000 + slot*2048);
        memoryAR(); memoryR({slot,0,0,0}); r({slot,0,0,0});
    }
    CHECK(reg(24) == 0);
    sendWrite(TX+511*16,txdd);
    // The previous DD released all 512 TX rows. Restore 511 of them.
    for (unsigned slot=0; slot<511; ++slot)
        fetch(TX+16*slot, desc(TBASE,64), desc(TP+slot*TAG,64));
    auto full = slotLatency(511);
    CHECK(full == first);
    u64 shared = 0x400000+511*2048;
    ar(1024*TAG+shared); memoryAR(); memoryR({}); r({});
    sendWrite(1024*TAG+shared,{},false);
    ar(512*TAG+shared); r({},true,2);
    sendWrite(TX+511*16,txdd);
    sendWrite(512*TAG+shared,{});
    CHECK(reg(24) == 2 && reg(4) == 1);
    std::cout << "PASS 1024 active slots, cross-bank sharing, grant cycles at 0/1/1023 other slots="
              << full << std::endl;

    config(); start();
    fetch(TX, desc(TBASE,64), desc(TP,64));
    ar(TP); memoryAR();
    ar(RX); memoryAR(); // ring AR while the earlier data read is in flight
    aw(TX); w(txdd);
    memoryR({1,2,3,4}); memoryR(desc(BASE));
    tick(8); r({1,2,3,4});
    expectAW=expectW=true;
    r(desc(RP)); forward({txdd}); memoryB(); b();
    ar(TP); r({}, true, 2);
    fetch(TX+16, desc(TBASE,64), desc(TP+TAG,64));
    fetch(TX+32, desc(TBASE,64), desc(TP+2*TAG,64));
    aw(TX+32);
    U(wstrb) = 65535; U(wlast) = 1; U(wvalid) = 1;
    std::copy(txdd.begin(),txdd.end(),&U(wdata)[0]);
    ar(TP+TAG); U(wvalid) = 0;
    expectAW = expectW = true;
    r({},true,2); forward({txdd}); memoryB(); b();
    CHECK(reg(24) == 2);
    ar(RX); r({}, true, 2); fault(3);
    std::cout << "PASS same-ID ring AR and TX DD after data RLAST, simultaneous DD priority, active-slot refetch\n";

    // No fixed RS interval. Issue DD only at the actual end, including
    // a span crossing the physical end of a non-512-slot TX ring.
    for (unsigned depth : {64u,128u,256u,512u}) {
        config(depth, true, true); start();
        unsigned head=0;
        for (unsigned span : {1u,7u,32u,depth-42,5u,13u}) {
            for (unsigned j=0; j<span; ++j) {
                unsigned slot=(head+j)%depth;
                auto raw=desc(TBASE,64), tagged=desc(TP+slot*TAG,64);
                if (j+1!=span) { raw[2] &= ~0x08000000u; tagged[2] &= ~0x08000000u; }
                fetch(TX+slot*16,raw,tagged);
            }
            unsigned end=(head+span-1)%depth;
            ar(TP+head*TAG); memoryAR();
            aw(TX+16*end); w(txdd);
            memoryR({}); tick(8); r({}); forward({txdd});
            ar(TP+head*TAG); r({},true,2);
            memoryB(); b();
            for (unsigned j=0; j<span; ++j) {
                ar(TP+((head+j)%depth)*TAG); r({},true,2);
            }
            head=(end+1)%depth;
        }
        CHECK(reg(4)==1 && reg(24)==depth+22);
    }
    config(64); start();
    for (unsigned j=0; j<4; ++j) fetch(TX+16*j,desc(TBASE,64),desc(TP+j*TAG,64));
    aw(TX+32,4,2); streamWrite({txdd,txdd},2); memoryB(); b();
    for (unsigned j=0; j<4; ++j) { ar(TP+j*TAG); r({},true,2); }
    sendWrite(TX+48,txdd,false); fault(3);
    config(); start(); fetch(TX,desc(TBASE,64),desc(TP,64));
    ar(TX+32); r({},true,2); fault(3); CHECK(reg(12)==65538);
    config(); start(); fetch(TX,desc(TBASE,64),desc(TP,64));
    fetch(TX+16,desc(TBASE,64),desc(TP+TAG,64));
    aw(TX+16); w(txdd); forward({txdd}); memoryB(2); b(2); fault(5);
    ar(TP); r({},true,2); ar(TP+TAG); r({},true,2); clear();
    config(); start(); ar(TX); memoryAR();
    memoryR({TBASE,0,0x22300040,0x100000}); r({},true,2); fault(2);
    std::cout << "PASS dynamic TX DD, variable RS, four ring wraps, hole and B failure\n";

    // No RLAST yet. The first mapping already works, and an error on
    // the second descriptor poisons the remainder without undoing it.
    config(); start();
    ar(RX,4,3); memoryAR();
    memoryR(desc(BASE),false); r(desc(RP),false);
    sendWrite(RP,{});
    memoryR(desc(BASE+2048),false,2); memoryR(desc(BASE+4096));
    r({},false,2); r({},true,2); fault(5);
    CHECK(reg(12)==1);
    sendWrite(RP,{},false); fault(5);
    std::cout << "PASS early publication, late RRESP and poisoned suffix\n";

    config(); start();
    fetch(TX,desc(TBASE,64),desc(TP,64));
    fetch(TX+16,desc(TBASE,64),desc(TP+TAG,64));
    fetch(TX+32,desc(TBASE,64),desc(TP+2*TAG,64));
    for (unsigned i=0; i<8; ++i) { ar(TP+TAG+16*(i%4)); memoryAR(); }
    w(txdd); aw(TX); tick(16); // Full snapshot, W before AW.
    for (unsigned i=0; i<8; ++i) {
        memoryR({i,1,2,3}); tick(4); r({i,1,2,3});
    }
    forward({txdd}); memoryB(); b();
    sendWrite(TX+32,txdd);
    ar(TP+TAG); r({},true,2);
    fetch(RX,desc(BASE),desc(RP));
    for (unsigned i=0; i<8; ++i) {
        Word v{i,4,5,6};
        aw(RP+16*i); w(v); forward({v});
    }
    aw(RX); w(rxdd); tick(16);
    for (unsigned i=0; i<8; ++i) {
        memoryB();
        if (i==7) expectAW = expectW = true;
        b();
    }
    forward({rxdd}); memoryB(); b();
    sendWrite(RP,{},false);
    CHECK(reg(24)==2);
    std::cout << "PASS eight reads and eight writes outstanding, RX data B fence\n";

    config(); start();
    fetch(TX,desc(TBASE,64),desc(TP,64));
    ar(TP); memoryAR(); ar(TP+16,4,1,6); tick(16);
    U(arid)=7; memoryR({}); r({});
    U(arid)=6; memoryAR(); memoryR({}); r({});
    fetch(RX,desc(BASE),desc(RP));
    aw(RP); w({}); forward({{}});
    aw(RP+16,4,1,4); w({}); tick(16);
    U(awid)=3; memoryB(); expectAW=expectW=true; b();
    U(awid)=4; forward({{}}); memoryB(); b();
    clippedWrite(RP+2032,RP,4,2);
    aw(RP+2048,4,2); w({},65535,false); tick(16); w({}); b(2);
    CHECK(reg(24)==1 && reg(4)==1);
    std::cout << "PASS AXI ID fence, masked tail and disjoint write denial\n";

    config(); start();
    fetch(TX,desc(TBASE+3,40),desc(TP+3,40));
    ar(TP,4,3); memoryAR();
    const Word ones3{~0u,~0u,~0u,~0u};
    memoryR(ones3,false); r(laneWord(ones3,0xfff8),false);
    memoryR(ones3,false); r(ones3,false);
    memoryR(ones3); r(laneWord(ones3,0x7ff));
    std::cout << "PASS streaming data with masked first and last beats\n";

    config(); start();
    fetch(RX, desc(BASE), desc(RP));
    ar(RX); r({},true,2); fault(3);
    config(); start(); sendWrite(RX,rxdd,false); fault(3);
    config(); start(); sendWrite(RX,rxdd,false,4,0xfffe); fault(4);
    config(); start(); ar(TX); memoryAR(); memoryR(desc(TBASE,1515)); r({},true,2); fault(2);
    config(); start(); ar(RX); memoryAR(); memoryR(desc(RP)); r({},true,2); fault(2);
    config(); start(); ar(RX); memoryAR(); memoryR(desc(TX)); r({},true,2); fault(6);
    config(); start(); fetch(RX,desc(BASE),desc(RP));
    sendWrite(RX,{0,0,1,42},false); fault(2);
    config(); start(); ar(RX); memoryAR(); memoryR({},true,3); r({},true,3); fault(5);
    config(); start(); fetch(RX,desc(BASE),desc(RP));
    aw(RX); w(rxdd); forward({rxdd}); memoryB(2); b(2); fault(5);
    sendWrite(RP,{},false); fault(5); CHECK(reg(24) == 0); clear();
    config(); start(); ar(RX,4,1,1,0); r({},true,2); fault(4);
    config(); start(); aw(RX,4,2); w(rxdd,65535,false); w(rxdd); b(2); fault(3);
    std::cout << "PASS fault codes, first error, malformed and downstream responses\n";

    config(); start();
    fetch(TX,desc(TBASE,64),desc(TP,64));
    ar(TP); memoryAR(); mmio(0,2); CHECK(reg(4) == 2);
    sendWrite(RP,{},false); CHECK(reg(24) == 0);
    memoryR({}); tick(5); CHECK(reg(4) == 2);
    r({}); tick(); CHECK(reg(4) == 3);
    mmio(0,4); ar(TP); r({},true,2);
    config(); start(); ar(RX); memoryAR(); reset(); CHECK(reg(4) == 0);
    std::cout << "PASS stop with outstanding read, clear and reset\n";
}
