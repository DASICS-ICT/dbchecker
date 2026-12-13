`timescale 1ns/1ps
// Supplement to the SoC regression: directly stall the Ring's consumers.
// In the integrated design, the refill FIFO is as deep as the entire Ring,
// so a pending refill cannot naturally encounter a full FIFO.
module ring_reservation_tb;
    logic clock=0, reset=1;
    always #5 clock=~clock;
    logic in_valid=0, in_ready, issue_ready=0, issue_valid;
    logic [63:0] in_addr=0;
    logic [5:0] issue_slot, retire_slot=0;
    logic [15:0] issue_index, retire_index=0;
    logic [127:0] issue_dbte;
    logic retire_valid=0;
    logic lookup_ready=0, lookup_valid, refill_ready=0, refill_valid;
    logic [5:0] lookup_slot, refill_slot, lookup_done_slot, refill_done_slot;
    logic [15:0] lookup_index, refill_index, lookup_done_index, refill_done_index;
    logic lookup_done=0, refill_done=0;
    logic [127:0] lookup_data, refill_data;
    logic [1:0] lookup_status=0;
    logic free_active=0;
    logic [15:0] free_index=0;
    logic [63:0] revoked;
    logic [6:0] occupancy;
    integer cycles=0, lookups=0, refills=0, consecutive=0, last_lookup=-100;
    logic [1:0] response_status;
    integer completion_count=0, completion_consecutive=0;
    bit expected_complete=0;
    logic [5:0] expected_complete_slot;
    logic [15:0] expected_complete_index;
    always @(posedge clock) begin
        if (reset) begin
            expected_complete=0; completion_count=0; completion_consecutive=0;
        end else begin
            if (dut.refillCompleteValid !== expected_complete)
                $fatal(1,"Completion register added wrong latency");
            if (expected_complete) begin
                if (dut.refillComplete_key_slot!=expected_complete_slot ||
                    dut.refillComplete_key_index!=expected_complete_index ||
                    (issue_valid && issue_slot==expected_complete_slot))
                    $fatal(1,"Completion identity/owner mismatch");
                completion_count++;
                if (refill_done) completion_consecutive++;
            end
            expected_complete=refill_done;
            expected_complete_slot=refill_done_slot;
            expected_complete_index=refill_done_index;
        end
    end

    DBCheckerRequestRing dut (
        .clock(clock), .reset(reset), .in_ready(in_ready), .in_valid(in_valid),
        .in_bits_axi_a_addr(in_addr), .in_bits_axi_a_id(5'd0),
        .in_bits_axi_a_size(3'd4), .in_bits_axi_a_len(8'd0),
        .in_bits_axi_a_burst(2'd1), .in_bits_axi_a_cache(4'd3),
        .in_bits_axi_a_lock(1'b0), .in_bits_axi_a_prot(3'd2),
        .in_bits_axi_a_qos(4'd0), .in_bits_axi_a_region(4'd0),
        .in_bits_is_write(1'b0), .in_bits_bypass(1'b0),
        .issue_ready(issue_ready), .issue_valid(issue_valid),
        .issue_bits_key_slot(issue_slot), .issue_bits_key_index(issue_index),
        .issue_bits_dbte(issue_dbte),
        .retire_valid(retire_valid), .retire_bits_slot(retire_slot), .retire_bits_index(retire_index),
        .lookup_req_ready(lookup_ready), .lookup_req_valid(lookup_valid),
        .lookup_req_bits_slot(lookup_slot), .lookup_req_bits_index(lookup_index),
        .lookup_done_valid(lookup_done), .lookup_done_bits_key_slot(lookup_done_slot),
        .lookup_done_bits_key_index(lookup_done_index), .lookup_done_bits_status(response_status),
        .lookup_done_bits_dbte(lookup_data),
        .refill_req_ready(refill_ready), .refill_req_valid(refill_valid),
        .refill_req_bits_slot(refill_slot), .refill_req_bits_index(refill_index),
        .refill_done_valid(refill_done), .refill_done_bits_key_slot(refill_done_slot),
        .refill_done_bits_key_index(refill_done_index), .refill_done_bits_status(2'd0),
        .refill_done_bits_used_credit(1'b1),
        .refill_copy_valid(refill_done), .refill_copy_bits_key_slot(refill_done_slot),
        .refill_copy_bits_key_index(refill_done_index), .refill_copy_bits_dbte(refill_data),
        .free_window_active(free_active), .free_window_clear_all(1'b0),
        .free_window_index(free_index), .cache_ready(1'b1),
        .revoked_now(revoked), .occupancy(occupancy)
    );

    // Mock consumers return a result one cycle after their input handshake.
    // Payloads encode the request identity so incorrect key/data pairing fails.
    always @(posedge clock) begin
        cycles<=cycles+1;
        if (reset) begin
            lookup_done<=0; refill_done<=0;
            lookups<=0; refills<=0; consecutive<=0; last_lookup<=-100;
        end else begin
            lookup_done<=lookup_valid && lookup_ready;
            refill_done<=refill_valid && refill_ready;
            if (lookup_valid && lookup_ready) begin
                lookup_done_slot<=lookup_slot; lookup_done_index<=lookup_index;
                lookup_data<=128'(lookup_index); response_status<=lookup_status;
                lookups<=lookups+1;
                if (last_lookup==cycles-1) consecutive<=consecutive+1;
                last_lookup<=cycles;
            end
            if (refill_valid && refill_ready) begin
                refill_done_slot<=refill_slot; refill_done_index<=refill_index;
                refill_data<=128'(refill_index); refills<=refills+1;
            end
        end
    end
    task automatic tick;
        @(posedge clock); #1;
    endtask
    task automatic restart;
        @(negedge clock);
        reset=1; in_valid=0; issue_ready=0; retire_valid=0; free_active=0;
        lookup_ready=0; refill_ready=0; lookup_status=0;
        repeat(3) tick();
        @(negedge clock); reset=0;
    endtask
    task automatic enqueue(input logic [15:0] idx);
        @(negedge clock); in_valid=1; in_addr={idx,48'h6000_0000};
        do @(posedge clock); while (!in_ready);
        @(negedge clock); in_valid=0;
    endtask
    task automatic free_pending(input logic [15:0] idx);
        @(negedge clock); free_active=1; free_index=idx;
        #1;
        if ((lookup_valid && lookup_index==idx) || (refill_valid && refill_index==idx))
            $fatal(1,"Revoked pending request still presented");
        tick();
        @(negedge clock); free_active=0;
    endtask
    task automatic retire_one(input logic [15:0] idx, input bit invalid_entry=0);
        while (!issue_valid) tick();
        @(negedge clock);
        if (issue_index!=idx || issue_dbte !== (invalid_entry ? 128'd0 : 128'(idx)))
            $fatal(1,"Wrong issued identity/data index=%h expected=%h",issue_index,idx);
        if (invalid_entry && !revoked[issue_slot]) $fatal(1,"Lost revocation");
        retire_slot=issue_slot; retire_index=issue_index; issue_ready=1;
        tick();
        @(negedge clock); issue_ready=0;
        repeat(2) tick();
        @(negedge clock); retire_valid=1;
        tick();
        @(negedge clock); retire_valid=0;
    endtask

    initial begin
        restart();
        enqueue(16'h5);
        while (!lookup_valid) tick();
        repeat(8) begin
            tick();
            if (!lookup_valid || lookup_index!=5 || lookup_slot!=0 || issue_valid || occupancy!=1)
                $fatal(1,"Lookup reservation did not hold under backpressure");
        end
        free_pending(16'h5);
        retire_one(16'h5,1);
        if (lookups!=0 || refills!=0 || occupancy!=0) $fatal(1,"Cancelled lookup leaked a task");

        restart(); lookup_ready=1; lookup_status=1;
        enqueue(16'h6);
        while (!refill_valid) tick();
        repeat(8) begin
            tick();
            if (!refill_valid || refill_index!=6 || refill_slot!=0 || issue_valid || occupancy!=1)
                $fatal(1,"Refill reservation did not hold under backpressure");
        end
        free_pending(16'h6);
        retire_one(16'h6,1);
        if (lookups!=1 || refills!=0 || occupancy!=0) $fatal(1,"Cancelled refill leaked a task");

        restart(); lookup_ready=1; lookup_status=1;
        enqueue(16'h7);
        while (!refill_valid) tick();
        repeat(8) tick();
        @(negedge clock); refill_ready=1;
        retire_one(16'h7);
        if (lookups!=1 || refills!=1 || occupancy!=0) $fatal(1,"Refill did not resume exactly once");

        // A new FREE and reservation coincide. Keep issue ready to expose an
        // accidental same-cycle issue of the still-unowned, revoked request.
        restart(); lookup_ready=1;
        enqueue(16'h8);
        free_active=1; free_index=8; issue_ready=1;
        #1;
        if (!dut.lookupReserve || issue_valid) $fatal(1,"Same-cycle FREE/reserve was not exercised safely");
        tick();
        if (!dut.lookupPendingValid || lookup_valid || issue_valid)
            $fatal(1,"Reserved revoked slot escaped before cancellation");
        @(negedge clock); issue_ready=0;
        tick();
        @(negedge clock); free_active=0;
        retire_one(16'h8,1);
        if (lookups!=0 || occupancy!=0) $fatal(1,"Same-cycle FREE leaked a lookup");

        restart(); lookup_ready=1;
        // Continuous ingress: one selected lookup per cycle after startup.
        @(negedge clock); in_valid=1;
        for (int i=0;i<32;i++) begin
            in_addr={16'(16'h100+i),48'h6000_0000};
            if (!in_ready) $fatal(1,"Unexpected input stall in half-full Ring");
            tick(); @(negedge clock);
        end
        in_valid=0;
        repeat(5) tick();
        if (lookups!=32 || consecutive!=31 || occupancy!=32)
            $fatal(1,"Reservation stage inserted bubbles: queries=%0d consecutive=%0d",lookups,consecutive);
        for (int i=0;i<32;i++) retire_one(16'h100+i);
        if (occupancy!=0) $fatal(1,"Ring failed to drain");
        // Consecutive misses exercise one raw refill completion and one
        // previously registered notification per cycle after startup.
        restart(); lookup_ready=1; lookup_status=1; refill_ready=1;
        @(negedge clock); in_valid=1;
        for (int i=0;i<32;i++) begin
            in_addr={16'(16'h400+i),48'h6000_0000};
            tick(); @(negedge clock);
        end
        in_valid=0;
        repeat(10) tick();
        if (refills!=32 || completion_count!=32 || completion_consecutive!=31)
            $fatal(1,"Registered refill completion inserted bubbles");
        for (int i=0;i<32;i++) retire_one(16'h400+i);
        if (occupancy!=0) $fatal(1,"Consecutive refill completions did not drain");
        // Fill every slot without issue. Hold the 65th request while full,
        // then retire slot zero. It must be accepted on the following edge,
        // never on the edge that releases the full ring's head.
        restart(); lookup_ready=1;
        for (int i=0;i<64;i++) enqueue(16'h200+i);
        repeat(5) tick();
        if (occupancy!=64 || in_ready || lookups!=64) $fatal(1,"Physical Ring did not fill");
        @(negedge clock); in_valid=1; in_addr={16'h300,48'h6000_0000};
        repeat(4) begin
            tick();
            if (occupancy!=64 || in_ready) $fatal(1,"Full Ring accepted input without space");
        end
        @(negedge clock); issue_ready=1;
        if (!issue_valid || issue_index!=16'h200 || issue_slot!=0) $fatal(1,"Wrong full-ring head");
        retire_slot=issue_slot; retire_index=issue_index;
        tick();
        @(negedge clock); issue_ready=0; retire_valid=1;
        #1;
        if (in_ready) $fatal(1,"Retire still feeds full-ring input ready combinationally");
        tick();
        if (occupancy!=63 || !in_ready) $fatal(1,"Ingress did not resume after registered release");
        @(negedge clock); retire_valid=0;
        tick();
        if (occupancy!=64 || in_ready) $fatal(1,"Held request was not accepted exactly once");
        @(negedge clock); in_valid=0;
        for (int i=1;i<64;i++) retire_one(16'h200+i);
        retire_one(16'h300);
        if (occupancy!=0 || lookups!=65) $fatal(1,"Full-ring wrap/reuse did not drain exactly once");
        $display("RING RESERVATION SV: PASS lookup/refill hold, cancellation, 32 consecutive queries/refill completions, full-ring release bubble, held input, wrap/reuse and drain");
        $finish;
    end
    initial begin
        #100000;
        $fatal(1,"Ring reservation test timed out");
    end
endmodule
