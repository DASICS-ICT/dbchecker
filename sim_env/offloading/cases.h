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
    // Normal reuse needs neither a port stop nor a control-plane write.
    fetch(TX, desc(TBASE,64), desc(TP,64));
    for (unsigned i = 0; i < 4; ++i) {
        auto delta = i * 4096;
        fetch(RX, desc(BASE + delta), desc(RP + delta));
        sendWrite(RP + delta, {i,0,0,0});
        sendWrite(RX, rxdd);
        sendWrite(RP + delta, {}, false);
        ar(TP); memoryAR(); memoryR({i,1,2,3}); r({i,1,2,3});
    }
    CHECK(reg(OFF_DENIED) == 4 && reg(OFF_STATE) == OFF_RUN);
    // Port shutdown also clears unused descriptors that never receive DD.
    fetch(RX, desc(BASE), desc(RP));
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
    for (int i = 0; i < 4; ++i) {
        Word word{unsigned(i),2,3,4};
        if (i == 0) aw(RP, 4, 4);
        w(word, 65535, i == 3);
    }
    forward({{0,2,3,4},{1,2,3,4},{2,2,3,4},{3,2,3,4}});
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
    for (int i = 0; i < 4; ++i) memoryR({1,2,3,4}, i == 3);
    for (int i = 0; i < 4; ++i) r({1,2,3,4}, i == 3);
    ar(TP + 63, 0, 2); r({}, false, 2); r({}, true, 2);
    ar(TP, 4, 1, 23); r({}, true, 2);
    sendWrite(TP, {}, false);
    sendWrite(TX, txdd);
    ar(TP); r({}, true, 2);
    CHECK(reg(24) == 10 && reg(4) == 1);
    std::cout << "PASS tagged DMA, source, direction, bounds and RLAST\n";

    // The interval includes only strobed bytes. Exercise unaligned, sparse
    // writes at both ends and reads that cross the 16-byte beat boundary.
    config(); start();
    fetch(RX, desc(BASE+3), desc(RP+3));
    sendWrite(RP, {}, true, 4, 0x4008);
    sendWrite(RP, {}, false, 4, 0x4004);
    sendWrite(RP+2048, {}, true, 4, 0x5);
    sendWrite(RP+2048, {}, false, 4, 0x9);
    sendWrite(RP+5, {}, true, 3, 0xa0);
    sendWrite(RP, {}, false, 4, 0);
    CHECK(reg(24) == 3);
    fetch(TX, desc(TBASE+7,12), desc(TP+7,12));
    ar(TP+7,3,2); memoryAR();
    Word ones{~0u,~0u,~0u,~0u};
    memoryR(ones,false); memoryR(ones);
    r(laneWord(ones,0x80),false); r(laneWord(ones,0xff00));
    ar(TP+7,3,3); memoryAR();
    memoryR(ones,false); memoryR(ones,false); memoryR(ones);
    r(laneWord(ones,0x80),false); r(laneWord(ones,0xff00),false); r(laneWord(ones,0x0007));
    ar(TP,4,2); memoryAR();
    memoryR(ones,false); memoryR(ones);
    r(laneWord(ones,0xff80),false); r(laneWord(ones,0x0007));
    ar(TP+7,3,4); r({},false,2); r({},false,2); r({},false,2); r({},true,2);
    ar(TP-16,4,1); r({},true,2);
    sendWrite(TX, txdd);
    u64 pbase = 0x107339a80ull, ptp = 513 * TAG + pbase;
    fetch(TX, desc(pbase,1500), desc(ptp,1500));
    for (auto [off, beats] : std::array<std::pair<u64,int>,4>{{{0,32},{512,32},{1024,24},{1408,6}}}) {
        ar(ptp + off, 4, beats); memoryAR();
        for (int i = 0; i < beats; ++i) memoryR(ones, i + 1 == beats);
        for (int i = 0; i < beats; ++i)
            r(off == 1408 && i == 5 ? laneWord(ones, 0x0fff) : ones, i + 1 == beats);
    }
    ar(ptp + 1408, 4, 7);
    for (int i = 0; i < 7; ++i) r({}, i == 6, 2);
    ar(ptp + 1500, 2, 1); r({}, true, 2);
    CHECK(reg(24) == 7 && reg(4) == 1);
    std::cout << "PASS sparse WSTRB and beat-expanded TX read masking\n";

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
    CHECK(first == second && first == 5);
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

    config(); start();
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
    ar(RX); tick(10);  // CLOSING must wait for B without holding BREADY low.
    memoryB(); expectAR = true; b(); memoryAR();
    memoryR(desc(BASE+4096)); r(desc(RP+4096));
    sendWrite(RP, {}, false); sendWrite(RP+4096, {});
    std::cout << "PASS split descriptors, W strobes, delayed B and reuse\n";

    config(); start();
    ar(RX, 4, 2); memoryAR();
    memoryR(desc(BASE), false); memoryR(desc(TX));
    r({},false,2); r({},true,2); fault(6);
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
        for (unsigned j = 0; j < n; ++j)
            memoryR(desc(BASE+1024*j),j+1 == n);
        t0 = cycles;
        WAIT(U(rvalid));
        CHECK(cycles - t0 == 4*n + 1);
        std::cout << "LATENCY batch=" << n << " cycles=" << cycles-t0 << std::endl;
        for (unsigned j = 0; j < n; ++j)
            r(desc(RP+(TAG+1024)*j),j+1 == n);
    }
    config(); start();
    ar(RX, 4, 32); memoryAR();
    for (int i = 0; i < 32; ++i) memoryR(desc(BASE+2048*i),i==31);
    for (int i = 0; i < 32; ++i) r(desc(RP+(TAG+2048)*i),i==31);
    fetch(RX, desc(BASE), desc(RP));
    sendWrite(RP, {});
    aw(RX,4,32);
    for (int i = 0; i < 32; ++i) w(rxdd,65535,i==31);
    forward(std::vector<Word>(32,rxdd)); memoryB(); b();
    sendWrite(RP, {}, false);
    sendWrite(RP+31*(TAG+2048), {}, false);
    CHECK(reg(24) == 2);
    std::cout << "PASS all-or-nothing fetch and 32-slot completion\n";

    auto lastSlotLatency = [&]() {
        ar(TX+511*16); memoryAR(); memoryR(desc(0x400000+511*2048,64));
        auto begin = cycles;
        WAIT(U(rvalid));
        auto delay = cycles - begin;
        r(desc(1024*TAG+0x400000+511*2048,64));
        return delay;
    };
    config(); start();
    CHECK(lastSlotLatency() == first);
    sendWrite(TX+511*16,txdd);
    fetch(RX,desc(BASE),desc(RP));
    CHECK(lastSlotLatency() == first);

    // Fill every physical row independently of the driver's one-empty-slot policy.
    config(); start();
    for (unsigned tx = 0; tx < 2; ++tx) {
        u64 base = tx ? 0x800000 : 0x400000;
        unsigned len = tx ? 64 : 0;
        for (int chunk = 0; chunk < 512; chunk += 32) {
            ar((tx ? TX : RX) + chunk*16,4,32);
            memoryAR();
            for (int j = 0; j < 32; ++j)
                memoryR(desc(base + 2048*(chunk+j),len), j == 31);
            for (int j = 0; j < 32; ++j) {
                u64 slot = chunk+j, tag = tx*512 + slot + 1;
                r(desc(tag*TAG + base + 2048*slot, len),j == 31);
            }
        }
    }
    for (unsigned slot = 0; slot < 512; ++slot) {
        sendWrite((slot+1)*TAG + 0x400000 + slot*2048, {slot,0,0,0});
        ar((slot+513)*TAG + 0x800000 + slot*2048);
        memoryAR(); memoryR({slot,0,0,0}); r({slot,0,0,0});
    }
    CHECK(reg(24) == 0);
    sendWrite(TX+511*16,txdd);
    auto full = lastSlotLatency();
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
    aw(TX); w(txdd); tick(8);
    memoryR({1,2,3,4}); tick(8);
    CHECK(!M(awvalid) && !M(wvalid));
    r({1,2,3,4}); forward({txdd}); memoryB(); b();
    ar(TP); r({}, true, 2);
    fetch(TX, desc(TBASE,64), desc(TP,64));
    aw(TX);
    U(wstrb) = 65535; U(wlast) = 1; U(wvalid) = 1;
    std::copy(txdd.begin(),txdd.end(),&U(wdata)[0]);
    ar(TP); U(wvalid) = 0;
    expectAW = expectW = true;
    r({},true,2); forward({txdd}); memoryB(); b();
    CHECK(reg(24) == 2);
    fetch(RX, desc(BASE), desc(RP));
    ar(RX); memoryAR(); sendWrite(RX, rxdd);
    memoryR(desc(BASE)); r({}, true, 2); fault(3);
    std::cout << "PASS TX read drain, simultaneous DD priority, stale reread\n";

    config(); start();
    fetch(RX, desc(BASE), desc(RP));
    ar(RX); memoryAR(); memoryR(desc(BASE+4096)); r({},true,2); fault(3);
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
    config(); start(); ar(RX,4,2); memoryAR(); memoryR({},true);
    r({},false,2); r({},true,2); fault(5);
    config(); start(); ar(RX,4,1,1,0); r({},true,2); fault(4);
    config(); start(); aw(RX,4,2); w(rxdd); b(2); fault(4);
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
