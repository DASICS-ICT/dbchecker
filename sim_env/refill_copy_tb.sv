`timescale 1ns/1ps
// Ring + real Refill; controlled cache acceptance exposes long copy-before-done
// intervals and a concurrent queued cancellation. Run after the SoC regression.
module refill_copy_tb;
    logic clock=0, reset=1;
    always #5 clock=~clock;
    logic in_valid=0, in_ready, issue_ready=0, issue_valid;
    logic [63:0] in_addr=0;
    logic [5:0] issue_slot, retire_slot=0;
    logic [15:0] issue_index, retire_index=0;
    logic [127:0] issue_dbte;
    logic retire_valid=0;
    logic lookup_ready=1, lookup_valid, refill_ready, refill_valid;
    logic [5:0] lookup_slot, refill_slot, lookup_done_slot, refill_done_slot;
    logic [15:0] lookup_index, refill_index, lookup_done_index, refill_done_index;
    logic lookup_done=0, refill_done;
    logic [127:0] lookup_data, refill_data;
    logic free_active=0;
    logic [15:0] free_index=0;
    logic [63:0] revoked;
    logic [6:0] occupancy;
    logic [1:0] response_status;

    logic copy_valid, used_credit;
    logic [5:0] copy_slot;
    logic [15:0] copy_index;
    logic [1:0] done_status;
    logic fill_valid, allow_fill=0, ar_valid, r_valid=0, r_ready;
    logic [47:0] ar_addr;
    logic [127:0] r_data;
    logic [1:0] r_resp=0;
    logic [6:0] credits;
    integer ar_count=0, copies=0, done_count=0;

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
        .refill_done_bits_key_index(refill_done_index), .refill_done_bits_status(done_status),
        .refill_done_bits_used_credit(used_credit),
        .refill_copy_valid(copy_valid), .refill_copy_bits_key_slot(copy_slot),
        .refill_copy_bits_key_index(copy_index), .refill_copy_bits_dbte(refill_data),
        .free_window_active(free_active), .free_window_clear_all(1'b0),
        .free_window_index(free_index), .cache_ready(1'b1),
        .revoked_now(revoked), .occupancy(occupancy)
    );


    DBCheckerRefill refill (
        .clock(clock), .reset(reset),
        .req_valid(refill_valid), .req_ready(refill_ready),
        .req_bits_slot(refill_slot), .req_bits_index(refill_index),
        .done_valid(refill_done), .done_bits_key_slot(refill_done_slot),
        .done_bits_key_index(refill_done_index), .done_bits_status(done_status),
        .done_bits_used_credit(used_credit),
        .copy_out_valid(copy_valid), .copy_out_bits_key_slot(copy_slot),
        .copy_out_bits_key_index(copy_index), .copy_out_bits_dbte(refill_data),
        .fill_offer_valid(fill_valid), .fill_take(fill_valid && allow_fill && !free_active),
        .free_window_active(free_active), .free_window_clear_all(1'b0),
        .revoked_now(revoked),
        .base(48'h100000), .limit(7'd1), .outstanding(credits),
        .m_axi_ar_valid(ar_valid), .m_axi_ar_ready(1'b1), .m_axi_ar_bits_addr(ar_addr),
        .m_axi_r_valid(r_valid), .m_axi_r_ready(r_ready),
        .m_axi_r_bits_data(r_data), .m_axi_r_bits_resp(r_resp),
        .m_axi_r_bits_last(1'b1)
    );
    function automatic logic [127:0] metadata(input logic [15:0] idx);
        return {idx[3:0],19'd0,(idx==9),1'b1,2'b11,5'd0,48'h60010000,48'h60000000};
    endfunction
    always @(posedge clock) begin
        if (reset) begin
            lookup_done<=0; r_valid<=0; ar_count<=0; copies<=0; done_count<=0;
        end else begin
            lookup_done<=lookup_valid && lookup_ready;
            if (lookup_valid && lookup_ready) begin
                lookup_done_slot<=lookup_slot; lookup_done_index<=lookup_index;
                lookup_data<=0; response_status<=1; // Always miss.
            end
            if (r_valid && r_ready) r_valid<=0;
            if (ar_valid) begin
                if (r_valid && !r_ready) $fatal(1,"Test memory overrun");
                r_valid<=1;
                r_data<=metadata(16'((ar_addr-48'h100000)>>4));
                r_resp<=((ar_addr-48'h100000)>>4)==10 ? 2'd2 : 2'd0;
                ar_count<=ar_count+1;
            end
            if (copy_valid) copies<=copies+1;
            if (refill_done) done_count<=done_count+1;
        end
    end
    task automatic tick;
        @(posedge clock); #1;
    endtask
    task automatic restart;
        @(negedge clock);
        reset=1; in_valid=0; issue_ready=0; retire_valid=0; free_active=0; allow_fill=0;
        repeat(3) tick();
        @(negedge clock); reset=0;
    endtask
    task automatic enqueue(input logic [15:0] idx);
        @(negedge clock); in_valid=1; in_addr={idx,48'h60000000};
        @(posedge clock);
        if (!in_ready) $fatal(1,"Unexpected ingress stall");
        @(negedge clock); in_valid=0;
    endtask
    task automatic held_copy(input logic [15:0] idx);
        while (!copy_valid) tick();
        repeat(8) begin
            if (copy_index!=idx || refill_data !== metadata(idx) || refill_done || issue_valid || credits!=1)
                $fatal(1,"Copy did not remain separate from completion");
            tick();
        end
    endtask
    task automatic retire_one(input logic [15:0] idx, input bit cancelled=0, input bit invalid_data=0);
        logic [127:0] expected;
        while (!issue_valid) tick();
        @(negedge clock);
        expected=metadata(idx);
        if (invalid_data) expected[103]=0;
        if (cancelled) expected=0;
        if (issue_index!=idx || issue_dbte !== expected || revoked[issue_slot]!==cancelled)
            $fatal(1,"Wrong issued identity/data/revocation index=%h expected=%h",issue_index,idx);
        retire_slot=issue_slot; retire_index=issue_index; issue_ready=1;
        tick();
        @(negedge clock); issue_ready=0; retire_valid=1;
        tick();
        @(negedge clock); retire_valid=0;
    endtask
    task automatic drained(input integer expected_ar, input integer expected_done);
        repeat(3) tick();
        if (occupancy || credits || copy_valid || ar_count!=expected_ar || done_count!=expected_done)
            $fatal(1,"Drain/transaction accounting failed");
    endtask
    initial begin
        restart(); enqueue(5); held_copy(5);
        @(negedge clock); allow_fill=1;
        retire_one(5); drained(1,1);

        restart(); enqueue(6); held_copy(6);
        @(negedge clock); free_active=1; free_index=6;
        #1;
        if (!copy_valid || !refill_done || done_status!=3 || !used_credit || fill_valid)
            $fatal(1,"FREE did not cancel ownership independently of copy");
        tick();
        @(negedge clock); free_active=0;
        retire_one(6,1); drained(1,1);

        // A has a copy but cannot finish. B has no credit and stays queued.
        // Cancel B while copying A: two different identities in the same cycle.
        restart(); enqueue(7); held_copy(7); enqueue(8);
        repeat(12) tick();
        @(negedge clock); free_active=1; free_index=8;
        #1;
        if (!copy_valid || copy_index!=7 || !refill_done || refill_done_index!=8 || used_credit || done_status!=3)
            $fatal(1,"Did not exercise independent copy and queued cancellation");
        tick();
        @(negedge clock); free_active=0; allow_fill=1;
        retire_one(7); retire_one(8,1); drained(1,2);

        // Refill has completed and released credit, but Ring still owns A.
        // A new FREE during this extra cycle must prevent use of its copy.
        restart(); enqueue(11); held_copy(11);
        @(negedge clock); allow_fill=1;
        #1;
        if (!refill_done || done_status!=0) $fatal(1,"Expected a successful raw completion");
        tick();
        if (credits!=0 || issue_valid || !dut.refillCompleteValid)
            $fatal(1,"Credit and Ring completion were not separated by one cycle");
        @(negedge clock); free_active=1; free_index=11;
        #1;
        if (issue_valid || dut.refillComplete_status!=0)
            $fatal(1,"Late FREE bypassed pending ownership or changed saved status");
        tick();
        @(negedge clock); free_active=0;
        retire_one(11,1); drained(1,1);

        restart(); enqueue(9); // NC completes without cache acceptance.
        retire_one(9); drained(1,1);
        restart(); enqueue(10); // Bad RRESP must clear v even on the independent copy.
        retire_one(10,0,1); drained(1,1);
        $display("REFILL COPY SV: PASS copy-before-done hold/resume, FREE, simultaneous other-slot cancellation, FREE after credit release, NC, bad response and drain");
        $finish;
    end
    initial begin
        #100000;
        $fatal(1,"Refill copy test timed out");
    end
endmodule
