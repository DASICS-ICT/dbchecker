// Included by the existing AXI VIP / interconnect SoC testbench.
// All stimulus uses the VIP agents. Hierarchical access only observes RTL.
    integer PIPE_D = 1 << $bits(`DBC.handler.ring.issue_bits_key_slot);
    integer pipe_cycles = 0, pipe_accepted = 0, pipe_issued = 0, pipe_retired = 0;
    integer pipe_meta_ar = 0, pipe_meta_done = 0, pipe_cancel_bus = 0, pipe_cancel_queue = 0;
    integer pipe_output_ar = 0, pipe_output_aw = 0;
    integer pipe_issue_cycle[128];
    integer pipe_errors = 0, pipe_revocations = 0, pipe_window_entries = 0;
    integer pipe_credit = 0, pipe_full = 0, pipe_max_credit = 0, pipe_max_occupancy = 0;
    integer pipe_p0_free = 0, pipe_p1_free = 0, pipe_p2_free = 0;
    integer pipe_commit_free = 0, pipe_stall[3] = '{default:0};
    integer pipe_lookup_veto = 0, pipe_refill_veto = 0, pipe_lookup_cancel = 0;
    integer pipe_lookup_pending = -1, pipe_refill_pending = -1;
    integer pipe_lookup_reservations = 0, pipe_refill_reservations = 0;
    integer pipe_lookup_local_cancel = 0, pipe_refill_local_cancel = 0;
    integer pipe_reserve_free = 0, pipe_pending_stall = 0, pipe_lookup_consecutive = 0;
    bit pipe_previous_lookup_fire = 0;
    integer pipe_complete_slot=-1, pipe_complete_status=0;
    bit pipe_complete_credit=0;
    integer pipe_completions=0, pipe_complete_free=0, pipe_complete_consecutive=0;
    integer pipe_copies=0, pipe_copy_wait=0, pipe_copy_revoked=0, pipe_copy_parallel_cancel=0;
    bit pipe_copied[128];
    bit [127:0] pipe_copy_data[128];
    localparam integer PIPE_CACHE_BITS = 16 - $bits(`DBC.cache.forwardTag);
    integer pipe_forward_hit = 0, pipe_forward_alias = 0, pipe_fill_only = 0, pipe_fill_other = 0;
    integer pipe_forward_pinned = 0, pipe_cross_bank = 0;
    bit pipe_forward_pending = 0, pipe_forward_same_index = 0;
    bit [127:0] pipe_forward_data;
    function automatic bit pipe_is_pinned(input bit [15:0] idx);
        return idx >= 16'hffe0;
    endfunction
    function automatic bit pipe_same_cache_row(input bit [15:0] a, input bit [15:0] b);
        if (pipe_is_pinned(a) != pipe_is_pinned(b)) return 0;
        if (pipe_is_pinned(a)) return a[4:0] == b[4:0];
        return a[PIPE_CACHE_BITS-1:0] == b[PIPE_CACHE_BITS-1:0];
    endfunction
    bit pipe_live[128], pipe_sent[128], pipe_revoke_state[128], pipe_bypass[128], pipe_bus_owner[128];
    bit [15:0] pipe_index[128];
    integer pipe_owner[128];
    bit [127:0] pipe_original[128];
    bit [127:0] pipe_expected_ar[$], pipe_expected_aw[$];
    bit [511:0] pipe_prev[3];
    bit pipe_held[3];
    bit [127:0] pipe_axi_prev[3];
    bit pipe_axi_held[3];

    wire [511:0] pipe_packet_0 = {`DBC.handler.fetch.out_bits_key_slot, `DBC.handler.fetch.out_bits_key_index, `DBC.handler.fetch.out_bits_request_axi_a_addr, `DBC.handler.fetch.out_bits_request_axi_a_id, `DBC.handler.fetch.out_bits_request_axi_a_size, `DBC.handler.fetch.out_bits_request_axi_a_len, `DBC.handler.fetch.out_bits_request_axi_a_burst, `DBC.handler.fetch.out_bits_request_axi_a_cache, `DBC.handler.fetch.out_bits_request_axi_a_lock, `DBC.handler.fetch.out_bits_request_axi_a_prot, `DBC.handler.fetch.out_bits_request_axi_a_qos, `DBC.handler.fetch.out_bits_request_axi_a_region, `DBC.handler.fetch.out_bits_request_is_write, `DBC.handler.fetch.out_bits_request_bypass, `DBC.handler.fetch.out_bits_dbte};
    wire pipe_valid_0 = `DBC.handler.fetch.out_valid;
    wire pipe_ready_0 = `DBC.handler.fetch.out_ready;
    wire [511:0] pipe_packet_1 = {`DBC.handler.range.out_bits_key_slot, `DBC.handler.range.out_bits_key_index, `DBC.handler.range.out_bits_request_axi_a_addr, `DBC.handler.range.out_bits_request_axi_a_id, `DBC.handler.range.out_bits_request_axi_a_size, `DBC.handler.range.out_bits_request_axi_a_len, `DBC.handler.range.out_bits_request_axi_a_burst, `DBC.handler.range.out_bits_request_axi_a_cache, `DBC.handler.range.out_bits_request_axi_a_lock, `DBC.handler.range.out_bits_request_axi_a_prot, `DBC.handler.range.out_bits_request_axi_a_qos, `DBC.handler.range.out_bits_request_axi_a_region, `DBC.handler.range.out_bits_request_is_write, `DBC.handler.range.out_bits_request_bypass, `DBC.handler.range.out_bits_dbte, `DBC.handler.range.out_bits_access_lo, `DBC.handler.range.out_bits_last_byte, `DBC.handler.range.out_bits_format_error};
    wire pipe_valid_1 = `DBC.handler.range.out_valid;
    wire pipe_ready_1 = `DBC.handler.range.out_ready;
    wire [511:0] pipe_packet_2 = {`DBC.handler.check.out_bits_key_slot, `DBC.handler.check.out_bits_key_index, `DBC.handler.check.out_bits_request_axi_a_addr, `DBC.handler.check.out_bits_request_axi_a_id, `DBC.handler.check.out_bits_request_axi_a_size, `DBC.handler.check.out_bits_request_axi_a_len, `DBC.handler.check.out_bits_request_axi_a_burst, `DBC.handler.check.out_bits_request_axi_a_cache, `DBC.handler.check.out_bits_request_axi_a_lock, `DBC.handler.check.out_bits_request_axi_a_prot, `DBC.handler.check.out_bits_request_axi_a_qos, `DBC.handler.check.out_bits_request_axi_a_region, `DBC.handler.check.out_bits_request_is_write, `DBC.handler.check.out_bits_error, `DBC.handler.check.out_bits_error_info_typ, `DBC.handler.check.out_bits_error_info_info, `DBC.handler.check.out_bits_error_info_addr};
    wire pipe_valid_2 = `DBC.handler.check.out_valid;
    wire pipe_ready_2 = `DBC.handler.check.out_ready;
    wire [127:0] pipe_attr_input = {`DBC.handler.ring.in_bits_axi_a_addr, `DBC.handler.ring.in_bits_axi_a_id, `DBC.handler.ring.in_bits_axi_a_size, `DBC.handler.ring.in_bits_axi_a_len, `DBC.handler.ring.in_bits_axi_a_burst, `DBC.handler.ring.in_bits_axi_a_cache, `DBC.handler.ring.in_bits_axi_a_lock, `DBC.handler.ring.in_bits_axi_a_prot, `DBC.handler.ring.in_bits_axi_a_qos, `DBC.handler.ring.in_bits_axi_a_region};
    wire [127:0] pipe_attr_check = {`DBC.handler.output_0.commit_bits_request_axi_a_addr, `DBC.handler.output_0.commit_bits_request_axi_a_id, `DBC.handler.output_0.commit_bits_request_axi_a_size, `DBC.handler.output_0.commit_bits_request_axi_a_len, `DBC.handler.output_0.commit_bits_request_axi_a_burst, `DBC.handler.output_0.commit_bits_request_axi_a_cache, `DBC.handler.output_0.commit_bits_request_axi_a_lock, `DBC.handler.output_0.commit_bits_request_axi_a_prot, `DBC.handler.output_0.commit_bits_request_axi_a_qos, `DBC.handler.output_0.commit_bits_request_axi_a_region};
    wire [127:0] pipe_attr_ar = {`DBC.m_axi_io_rx_ar_bits_addr, `DBC.m_axi_io_rx_ar_bits_id, `DBC.m_axi_io_rx_ar_bits_size, `DBC.m_axi_io_rx_ar_bits_len, `DBC.m_axi_io_rx_ar_bits_burst, `DBC.m_axi_io_rx_ar_bits_cache, `DBC.m_axi_io_rx_ar_bits_lock, `DBC.m_axi_io_rx_ar_bits_prot, `DBC.m_axi_io_rx_ar_bits_qos, `DBC.m_axi_io_rx_ar_bits_region};
    wire [127:0] pipe_attr_aw = {`DBC.m_axi_io_rx_aw_bits_addr, `DBC.m_axi_io_rx_aw_bits_id, `DBC.m_axi_io_rx_aw_bits_size, `DBC.m_axi_io_rx_aw_bits_len, `DBC.m_axi_io_rx_aw_bits_burst, `DBC.m_axi_io_rx_aw_bits_cache, `DBC.m_axi_io_rx_aw_bits_lock, `DBC.m_axi_io_rx_aw_bits_prot, `DBC.m_axi_io_rx_aw_bits_qos, `DBC.m_axi_io_rx_aw_bits_region};
    wire [127:0] pipe_attr_meta = {`DBC.m_axi_dbte_ar_bits_addr, `DBC.m_axi_dbte_ar_bits_size, `DBC.m_axi_dbte_ar_bits_len, `DBC.m_axi_dbte_ar_bits_burst, `DBC.m_axi_dbte_ar_bits_cache, `DBC.m_axi_dbte_ar_bits_prot};

    task automatic pipe_stable(input integer ch, input bit v, input bit r, input bit [511:0] data);
        if (pipe_held[ch] && (!v || data !== pipe_prev[ch]))
            $fatal(1, "Pipeline stage %0d changed while stalled", ch);
        pipe_held[ch] = v && !r;
        pipe_prev[ch] = data;
        if (v && !r) pipe_stall[ch]++;
    endtask

    task automatic pipe_axi_stable(input integer ch, input bit v, input bit r, input bit [127:0] data);
        if (pipe_axi_held[ch] && (!v || data !== pipe_axi_prev[ch]))
            $fatal(1, "AXI address channel %0d changed while stalled", ch);
        pipe_axi_held[ch] = v && !r;
        pipe_axi_prev[ch] = data;
    endtask

    always @(posedge aclk) begin : pipeline_scoreboard
        integer slot;
        bit [127:0] expected;
        bit final_error, expected_revoke;
        if (aresetn) begin
            pipe_cycles++;
            // Derive the expected collision result from accepted cache accesses,
            // not from the DUT's forwarding flag or copy-register contents.
            if (pipe_forward_pending) begin
                if (!`DBC.cache.lookup_done_valid || `DBC.cache.lookup_done_bits_dbte !== pipe_forward_data)
                    $fatal(1, "Cache read/write collision returned stale data");
                if (`DBC.cache.lookup_done_bits_status != 3 &&
                    `DBC.cache.lookup_done_bits_status != (pipe_forward_same_index ? 0 : 1))
                    $fatal(1, "Cache collision mixed data and tag identities");
            end
            pipe_forward_pending = `DBC.cache.lookup_req_valid && `DBC.cache.lookup_req_ready &&
                `DBC.cache.fill_take &&
                pipe_same_cache_row(`DBC.cache.lookup_req_bits_index, `DBC.cache.fill_offer_bits_key_index);
            if (`DBC.cache.lookup_req_valid && `DBC.cache.lookup_req_ready && `DBC.cache.fill_take &&
                pipe_is_pinned(`DBC.cache.lookup_req_bits_index) != pipe_is_pinned(`DBC.cache.fill_offer_bits_key_index) &&
                `DBC.cache.lookup_req_bits_index[PIPE_CACHE_BITS-1:0] ==
                `DBC.cache.fill_offer_bits_key_index[PIPE_CACHE_BITS-1:0]) begin
                pipe_cross_bank++;
            end
            if (pipe_forward_pending) begin
                pipe_forward_data = `DBC.cache.fill_offer_bits_dbte;
                pipe_forward_same_index = `DBC.cache.lookup_req_bits_index == `DBC.cache.fill_offer_bits_key_index;
                if (pipe_forward_same_index) pipe_forward_hit++;
                else pipe_forward_alias++;
                if (pipe_is_pinned(`DBC.cache.lookup_req_bits_index)) pipe_forward_pinned++;
            end else if (`DBC.cache.fill_take) begin
                if (`DBC.cache.lookup_req_valid && `DBC.cache.lookup_req_ready) pipe_fill_other++;
                else pipe_fill_only++;
            end
            for (int i=0;i<PIPE_D;i++) begin
                expected_revoke = pipe_live[i] && !pipe_bypass[i] &&
                    (pipe_revoke_state[i] || (`DBC.ctrl.free_window_active &&
                    !`DBC.ctrl.free_window_clear_all && pipe_index[i] == `DBC.ctrl.free_window_index));
                if (`DBC.handler.ring.revoked_now[i] !== expected_revoke)
                    $fatal(1, "Sticky revocation mismatch for slot %0d", i);
                if (expected_revoke) pipe_revoke_state[i] = 1;
            end
            // Pending ownership is separate from an engine's accepted task.
            // Track it from reserve/dispatch events and observed FREE, then
            // compare with the RTL register on the following clock.
            if (`DBC.handler.ring.lookupPendingValid !== (pipe_lookup_pending>=0) ||
                `DBC.handler.ring.refillPendingValid !== (pipe_refill_pending>=0))
                $fatal(1, "Reservation valid mismatch");
            if (pipe_lookup_pending>=0) begin
                slot=pipe_lookup_pending;
                if (`DBC.handler.ring.lookupPendingSlot != slot || pipe_owner[slot]!=3 || !pipe_live[slot])
                    $fatal(1, "Lookup reservation changed or lost ownership");
                if (`DBC.handler.ring.issue_valid && `DBC.handler.ring.issue_ready && `DBC.handler.ring.issue_bits_key_slot==slot)
                    $fatal(1, "Issued a pending lookup reservation");
                if (`DBC.handler.ring.lookupCancel !== pipe_revoke_state[slot])
                    $fatal(1, "Lookup reservation cancellation mismatch");
                if (pipe_revoke_state[slot]) begin
                    pipe_owner[slot]=0; pipe_lookup_pending=-1; pipe_lookup_local_cancel++;
                end
            end
            if (pipe_refill_pending>=0) begin
                slot=pipe_refill_pending;
                if (`DBC.handler.ring.refillPendingSlot != slot || pipe_owner[slot]!=4 || !pipe_live[slot])
                    $fatal(1, "Refill reservation changed or lost ownership");
                if (`DBC.handler.ring.issue_valid && `DBC.handler.ring.issue_ready && `DBC.handler.ring.issue_bits_key_slot==slot)
                    $fatal(1, "Issued a pending refill reservation");
                if (`DBC.handler.ring.refillCancel !== pipe_revoke_state[slot])
                    $fatal(1, "Refill reservation cancellation mismatch");
                if (!`DBC.handler.refill_req_ready) pipe_pending_stall++;
                if (pipe_revoke_state[slot]) begin
                    pipe_owner[slot]=0; pipe_refill_pending=-1; pipe_refill_local_cancel++;
                end
            end
            if (pipe_credit != `DBC.refill.outstanding)
                $fatal(1, "Refill credit mismatch expected=%0d actual=%0d", pipe_credit, `DBC.refill.outstanding);
            if (pipe_accepted - pipe_retired != `DBC.handler.ring.occupancy ||
                pipe_issued - pipe_retired != `DBC.handler.ring.issued_count)
                $fatal(1, "Ring occupancy/issued accounting mismatch");
            if (`DBC.handler.ring.occupancy > pipe_max_occupancy) pipe_max_occupancy = `DBC.handler.ring.occupancy;
            if (`DBC.refill.outstanding > pipe_max_credit) pipe_max_credit = `DBC.refill.outstanding;
            if (`DBC.handler.ring.occupancy == PIPE_D) pipe_full++;
            pipe_stable(0, pipe_valid_0, pipe_ready_0, pipe_packet_0);
            pipe_stable(1, pipe_valid_1, pipe_ready_1, pipe_packet_1);
            pipe_stable(2, pipe_valid_2, pipe_ready_2, pipe_packet_2);
            pipe_axi_stable(0, `DBC.m_axi_io_rx_ar_valid, `DBC.m_axi_io_rx_ar_ready, pipe_attr_ar);
            pipe_axi_stable(1, `DBC.m_axi_io_rx_aw_valid, `DBC.m_axi_io_rx_aw_ready, pipe_attr_aw);
            pipe_axi_stable(2, `DBC.m_axi_dbte_ar_valid, `DBC.m_axi_dbte_ar_ready, pipe_attr_meta);
            if (`DBC.handler.lookup_done_valid) begin
                slot = `DBC.handler.lookup_done_bits_key_slot;
                if (pipe_owner[slot] != 1) $fatal(1, "Lookup completion without owner");
                if ((`DBC.handler.lookup_done_bits_status == 3) !== pipe_revoke_state[slot])
                    $fatal(1, "Lookup cancellation disagrees with observed FREE");
                if (`DBC.handler.lookup_done_bits_status == 3) pipe_lookup_cancel++;
                pipe_owner[slot] = 0;
            end
            // Compare the delay stage against last cycle's observed raw done.
            // Credit belongs to raw done; Ring ownership persists until here.
            if (`DBC.handler.ring.refillCompleteValid !== (pipe_complete_slot>=0))
                $fatal(1,"Completion register valid mismatch");
            if (pipe_complete_slot>=0) begin
                slot=pipe_complete_slot;
                if (!pipe_live[slot] || pipe_owner[slot]!=5 || pipe_bus_owner[slot] ||
                    `DBC.handler.ring.refillComplete_key_slot!=slot ||
                    `DBC.handler.ring.refillComplete_key_index!=pipe_index[slot] ||
                    `DBC.handler.ring.refillComplete_status!=pipe_complete_status ||
                    `DBC.handler.ring.refillComplete_used_credit!=pipe_complete_credit)
                    $fatal(1,"Delayed completion lost identity/status/ownership");
                if (`DBC.handler.ring.issue_valid && `DBC.handler.ring.issue_bits_key_slot==slot)
                    $fatal(1,"Issue before registered completion was applied");
                if (`DBC.ctrl.free_window_active && !`DBC.ctrl.free_window_clear_all &&
                    pipe_index[slot]==`DBC.ctrl.free_window_index) pipe_complete_free++;
                if (`DBC.refill.done_valid) pipe_complete_consecutive++;
                pipe_owner[slot]=0; pipe_complete_slot=-1; pipe_completions++;
            end
            // Private copies are legal while revoked, but only for the live
            // bus owner. Completion may independently cancel another slot.
            if (`DBC.refill.copy_out_valid) begin
                slot=`DBC.refill.copy_out_bits_key_slot;
                if (!pipe_live[slot] || pipe_sent[slot] || pipe_owner[slot]!=2 || !pipe_bus_owner[slot] ||
                    pipe_index[slot] != `DBC.refill.copy_out_bits_key_index)
                    $fatal(1, "Refill copy wrote an unowned/reused identity");
                if (pipe_copied[slot] && pipe_copy_data[slot] !== `DBC.refill.copy_out_bits_dbte)
                    $fatal(1, "Repeated private copy changed data");
                pipe_copied[slot]=1;
                pipe_copy_data[slot]=`DBC.refill.copy_out_bits_dbte;
                pipe_copies++;
                if (pipe_revoke_state[slot]) pipe_copy_revoked++;
                if (!`DBC.refill.done_valid || `DBC.refill.done_bits_key_slot!=slot) pipe_copy_wait++;
                if (`DBC.refill.done_valid && !`DBC.refill.done_bits_used_credit) pipe_copy_parallel_cancel++;
            end
            if (`DBC.refill.done_valid) begin
                slot = `DBC.refill.done_bits_key_slot;
                if (pipe_owner[slot] != 2) $fatal(1, "Refill completion without owner");
                if (`DBC.refill.done_bits_used_credit &&
                    (!`DBC.refill.copy_out_valid || `DBC.refill.copy_out_bits_key_slot!=slot))
                    $fatal(1, "Bus completion without its same-cycle private copy");
                pipe_owner[slot] = 5;
                pipe_complete_slot=slot; pipe_complete_status=`DBC.refill.done_bits_status;
                pipe_complete_credit=`DBC.refill.done_bits_used_credit;
                if (`DBC.refill.done_bits_used_credit !== pipe_bus_owner[slot])
                    $fatal(1, "Completion credit disagrees with observed AR handshake");
                pipe_bus_owner[slot] = 0;
                pipe_meta_done++;
                if (`DBC.refill.done_bits_used_credit) pipe_credit--;
                if (`DBC.refill.done_bits_status == 3) begin
                    if (`DBC.refill.done_bits_used_credit) pipe_cancel_bus++;
                    else pipe_cancel_queue++;
                end
            end
            if (`DBC.handler.ring.retire_valid) begin
                slot = `DBC.handler.ring.retire_bits_slot;
                if (!pipe_live[slot] || !pipe_sent[slot] || pipe_owner[slot] != 0)
                    $fatal(1, "Premature or duplicate slot retirement");
                if (pipe_cycles - pipe_issue_cycle[slot] < 3) $fatal(1, "Issue-to-retire latency shorter than three stages");
                if (pipe_attr_check !== pipe_original[slot]) $fatal(1, "Request attributes changed in pipeline");
                final_error = `DBC.handler.output_0.commit_bits_error || pipe_revoke_state[slot];
                // The packed attribute suffix below the address occupies 34 bits.
                expected = pipe_attr_check;
                expected[97:34] = {final_error, 15'b0, `DBC.handler.output_0.commit_bits_request_axi_a_addr[47:0]};
                if (`DBC.handler.output_0.commit_bits_request_is_write) pipe_expected_aw.push_back(expected);
                else pipe_expected_ar.push_back(expected);
                if (final_error) pipe_errors++;
                if (`DBC.handler.ring.revoked_now[slot]) pipe_revocations++;
                if (`DBC.ctrl.free_window_active && !`DBC.ctrl.free_window_clear_all &&
                    `DBC.handler.ring.retire_bits_index == `DBC.ctrl.free_window_index) pipe_commit_free++;
                pipe_live[slot] = 0;
                pipe_retired++;
            end
            if (`DBC.m_axi_io_rx_ar_valid && `DBC.m_axi_io_rx_ar_ready) begin
                pipe_output_ar++;
                if (pipe_expected_ar.size() == 0) $fatal(1, "Unexpected output AR");
                expected = pipe_expected_ar.pop_front();
                if (pipe_attr_ar !== expected) $fatal(1, "Output AR/order mismatch actual=%h expected=%h", pipe_attr_ar, expected);
            end
            if (`DBC.m_axi_io_rx_aw_valid && `DBC.m_axi_io_rx_aw_ready) begin
                pipe_output_aw++;
                if (pipe_expected_aw.size() == 0) $fatal(1, "Unexpected output AW");
                expected = pipe_expected_aw.pop_front();
                if (pipe_attr_aw !== expected) $fatal(1, "Output AW/order mismatch actual=%h expected=%h", pipe_attr_aw, expected);
            end
            if (`DBC.handler.ring.in_valid && `DBC.handler.ring.in_ready) begin
                slot = `DBC.handler.ring.tail;
                if (pipe_live[slot]) $fatal(1, "Reused live ring slot");
                pipe_live[slot] = 1;
                pipe_sent[slot] = 0;
                pipe_copied[slot] = 0;
                pipe_original[slot] = pipe_attr_input;
                pipe_index[slot] = `DBC.handler.ring.in_bits_axi_a_addr[63:48];
                pipe_bypass[slot] = `DBC.handler.ring.in_bits_bypass;
                pipe_revoke_state[slot] = !pipe_bypass[slot] && `DBC.ctrl.free_window_active &&
                    !`DBC.ctrl.free_window_clear_all && pipe_index[slot] == `DBC.ctrl.free_window_index;
                pipe_accepted++;
                if (`DBC.ctrl.free_window_active && !`DBC.ctrl.free_window_clear_all &&
                    !`DBC.handler.ring.in_bits_bypass &&
                    `DBC.handler.ring.in_bits_axi_a_addr[63:48] == `DBC.ctrl.free_window_index) pipe_window_entries++;
            end
            if (`DBC.handler.ring.issue_valid && `DBC.handler.ring.issue_ready) begin
                slot = `DBC.handler.ring.issue_bits_key_slot;
                if (!pipe_live[slot] || pipe_sent[slot] || pipe_owner[slot] != 0)
                    $fatal(1, "Issue violated request ownership");
                if (pipe_copied[slot] && !pipe_revoke_state[slot] &&
                    `DBC.handler.ring.issue_bits_dbte !== pipe_copy_data[slot])
                    $fatal(1, "Issued metadata differs from private refill copy");
                pipe_sent[slot] = 1;
                pipe_issue_cycle[slot] = pipe_cycles;
                pipe_issued++;
            end
            if (`DBC.handler.lookup_req_valid && `DBC.handler.lookup_req_ready) begin
                slot = `DBC.handler.lookup_req_bits_slot;
                if (pipe_owner[slot] != 3 || pipe_lookup_pending!=slot || pipe_sent[slot])
                    $fatal(1, "Lookup dispatch without its reservation");
                if (pipe_revoke_state[slot]) $fatal(1, "Lookup accepted a revoked request");
                pipe_owner[slot] = 1;
                pipe_lookup_pending=-1;
                if (pipe_previous_lookup_fire) pipe_lookup_consecutive++;
            end
            pipe_previous_lookup_fire=`DBC.handler.lookup_req_valid && `DBC.handler.lookup_req_ready;
            if (`DBC.handler.refill_req_valid && `DBC.handler.refill_req_ready) begin
                slot = `DBC.handler.refill_req_bits_slot;
                if (pipe_owner[slot] != 4 || pipe_refill_pending!=slot || pipe_sent[slot])
                    $fatal(1, "Refill dispatch without its reservation");
                if (pipe_revoke_state[slot]) $fatal(1, "Refill accepted a revoked request");
                pipe_owner[slot] = 2;
                pipe_refill_pending=-1;
            end
            if (`DBC.handler.ring.lookupReserve) begin
                slot=`DBC.handler.ring.lookupSlot;
                if (pipe_lookup_pending>=0 || !pipe_live[slot] || pipe_owner[slot]!=0 || pipe_sent[slot])
                    $fatal(1, "Lookup reservation reused owned or issued slot");
                pipe_lookup_pending=slot; pipe_owner[slot]=3; pipe_lookup_reservations++;
                if (pipe_revoke_state[slot]) pipe_reserve_free++;
            end
            if (`DBC.handler.ring.refillReserve) begin
                slot=`DBC.handler.ring.refillSlot;
                if (pipe_refill_pending>=0 || !pipe_live[slot] || pipe_owner[slot]!=0 || pipe_sent[slot])
                    $fatal(1, "Refill reservation reused owned or issued slot");
                pipe_refill_pending=slot; pipe_owner[slot]=4; pipe_refill_reservations++;
                if (pipe_revoke_state[slot]) pipe_reserve_free++;
            end
            if (`DBC.m_axi_dbte_ar_valid && `DBC.m_axi_dbte_ar_ready) begin
                slot = `DBC.refill.arKey_slot;
                if (pipe_bus_owner[slot] || pipe_owner[slot] != 2) $fatal(1, "Duplicate or unowned metadata AR");
                pipe_bus_owner[slot] = 1;
                pipe_meta_ar++;
                pipe_credit++;
            end
            if (`DBC.ctrl.free_window_active && !`DBC.ctrl.free_window_clear_all) begin
                // Observe selected candidates even when FREE suppresses valid.
                if (`DBC.handler.ring.lookupPendingValid &&
                    `DBC.handler.lookup_req_bits_index == `DBC.ctrl.free_window_index) begin
                    pipe_lookup_veto++;
                    if (`DBC.handler.lookup_req_valid) $fatal(1, "FREE failed to veto selected lookup");
                end
                if (`DBC.handler.ring.refillPendingValid &&
                    `DBC.handler.refill_req_bits_index == `DBC.ctrl.free_window_index) begin
                    pipe_refill_veto++;
                    if (`DBC.handler.refill_req_valid) $fatal(1, "FREE failed to veto selected refill");
                end
                if (pipe_valid_0 && `DBC.handler.fetch.out_bits_key_index == `DBC.ctrl.free_window_index) pipe_p0_free++;
                if (pipe_valid_1 && `DBC.handler.range.out_bits_key_index == `DBC.ctrl.free_window_index) pipe_p1_free++;
                if (pipe_valid_2 && `DBC.handler.check.out_bits_key_index == `DBC.ctrl.free_window_index) pipe_p2_free++;
            end
        end
    end

    task automatic pipe_check(input bit ok, input string message);
        if (!ok) $fatal(1, "PIPELINE: %s", message);
    endtask

    task automatic pipe_metadata(input bit [15:0] idx, input bit nc, input bit dev,
                                 input bit [47:0] lo = 48'h6000_0000,
                                 input bit [47:0] hi = 48'h6001_0000, input bit valid_entry = 1);
        bit [127:0] dbte;
        dbte = {idx[3:0], 19'b0, nc, valid_entry, 1'b1, 1'b1, 4'b0, dev, hi, lo};
        slave_agent.mem_model.backdoor_memory_write(dbte_mb + (64'(idx) << 4), dbte);
    endtask

    task automatic pipe_read(input bit [15:0] idx, input bit [47:0] address,
                             input integer expected_resp = 0, input bit device = 1,
                             input integer beats = 1, input xil_axi_burst_t kind = XIL_AXI_BURST_TYPE_INCR);
        bit [32767:0] payload;
        xil_axi_resp_t [255:0] responses;
        xil_axi_data_beat [255:0] users;
        if (device)
            master_agent_1.AXI4_READ_BURST(3, {idx,address}, beats-1, XIL_AXI_SIZE_16BYTE,
                kind, XIL_AXI_ALOCK_NOLOCK, 3, 2, 0, 7, 0, payload, responses, users);
        else
            master_agent_0.AXI4_READ_BURST(3, {idx,address}, beats-1, XIL_AXI_SIZE_16BYTE,
                kind, XIL_AXI_ALOCK_NOLOCK, 3, 2, 0, 7, 0, payload, responses, users);
        for (int b = 0; b < beats; b++) begin
            if (expected_resp == 0) pipe_check(payload[b*128 +: 128] == 128'h123456789abcdef0fedcba9876543210, "Read payload mismatch");
            if (expected_resp >= 0) pipe_check(responses[b] == expected_resp,
                $sformatf("Read index=%h beat=%0d response=%0d expected=%0d", idx, b, responses[b], expected_resp));
        end
    endtask

    task automatic pipe_write(input bit [15:0] idx, input bit [47:0] address,
                              input integer expected_resp = 0, input bit device = 1);
        xil_axi_resp_t response;
        bit [32767:0] payload;
        xil_axi_data_beat [255:0] users;
        payload = 128'h123456789abcdef0fedcba9876543210;
        if (device)
            master_agent_1.AXI4_WRITE_BURST(5, {idx,address}, 0, XIL_AXI_SIZE_16BYTE,
                XIL_AXI_BURST_TYPE_INCR, XIL_AXI_ALOCK_NOLOCK, 3, 2, 0, 7, 0, payload, users, response);
        else
            master_agent_0.AXI4_WRITE_BURST(5, {idx,address}, 0, XIL_AXI_SIZE_16BYTE,
                XIL_AXI_BURST_TYPE_INCR, XIL_AXI_ALOCK_NOLOCK, 3, 2, 0, 7, 0, payload, users, response);
        if (expected_resp >= 0) pipe_check(response == expected_resp,
            $sformatf("Write index=%h response=%0d expected=%0d", idx, response, expected_resp));
    endtask

    task automatic pipe_free(input bit [15:0] idx);
        xil_axi_resp_t response;
        ctrl_agent.AXI4LITE_WRITE_BURST(reg_base + reg_chk_cmd, 0, 32'h80000000 | idx, response);
        pipe_check(response == XIL_AXI_RESP_OKAY, "FREE command rejected");
        wait_free_done();
    endtask

    task automatic pipe_mem_delay(input integer delay_cycles);
        slave_agent.mem_model.set_inter_beat_gap_delay_policy(XIL_AXI_MEMORY_DELAY_NOADJUST_FIXED);
        slave_agent.mem_model.set_inter_beat_gap(delay_cycles);
    endtask

    task automatic pipe_pause_aw(input integer cycles);
        axi_ready_gen ready_gen;
        ready_gen = new("pipeline_aw_backpressure");
        ready_gen.set_ready_policy(XIL_AXI_READY_GEN_SINGLE);
        ready_gen.set_low_time(cycles);
        slave_agent.wr_driver.set_awready_gen(ready_gen);
    endtask

    task automatic pipe_batch(input integer n, input bit wr, input bit [15:0] idx,
                              input integer expected_resp = -1, input bit device = 1);
        for (int i=0; i<n; i++) begin
            fork
                automatic int number = i;
                begin
                    if (wr) pipe_write(idx, 48'h6000_0000 + 16*number, expected_resp, device);
                    else pipe_read(idx, 48'h6000_0000 + 16*number, expected_resp, device);
                end
            join_none
        end
        wait fork;
    endtask

    task test_pipeline_cancel_queue();
        integer a, r, q, c;
        begin
            $display("PIPELINE TEST: queued cancellation and used_credit");
            pipe_metadata(16'h0a00, 1, 1);
            ctrl_agent.AXI4LITE_WRITE_BURST(reg_base + 32'h40, 0, 1, resp);
            pipe_check(resp == 0, "K=1 rejected while idle");
            pipe_mem_delay(200);
            a=pipe_accepted; r=pipe_meta_ar; q=pipe_cancel_queue; c=pipe_cancel_bus;
            fork
                pipe_batch(4, 0, 16'h0a00, 3);
                begin
                    wait(pipe_accepted >= a+4);
                    pipe_free(16'h0a00);
                end
            join
            pipe_check(pipe_cancel_queue > q && pipe_cancel_bus == c+1, "Expected both queued and bus-owned cancellation");
            pipe_check(pipe_meta_ar == r+1 && pipe_credit == 0, "Cancelled work retried or leaked credit");
            pipe_mem_delay(0);
            // Reused index authorizes a new request; the previous four failed.
            pipe_read(16'h0a00, 48'h6000_0000);
            ctrl_agent.AXI4LITE_WRITE_BURST(reg_base + 32'h40, 0, 32, resp);
            test_pass_count++;
        end
    endtask

    task test_pipeline_stalled_free();
        integer revoked_before, p0, p1, p2, ar;
        begin
            $display("PIPELINE TEST: FREE across full Fetch/Range/Check and held Output");
            pipe_metadata(16'h0b00, 0, 1);
            pipe_read(16'h0b00, 48'h6000_0000); // warm cache before applying AW pressure
            pipe_metadata(16'h0b10, 0, 0);
            pipe_read(16'h0b10, 48'h6000_0000, 0, 0);
            p0=pipe_p0_free; p1=pipe_p1_free; p2=pipe_p2_free; revoked_before=pipe_revocations;
            pipe_pause_aw(300);
            fork
                pipe_batch(4, 1, 16'h0b00);
                pipe_batch(4, 1, 16'h0b10, -1, 0);
                begin
                    wait(pipe_valid_0 && pipe_valid_1 && pipe_valid_2 && !pipe_ready_2);
                    pipe_free(16'h0b00);
                    pipe_free(16'h0b10);
                    slave_agent.set_nobackpressure_readies();
                end
            join
            pipe_check(pipe_p0_free>p0 && pipe_p1_free>p1 && pipe_p2_free>p2,
                       "FREE did not reach all three occupied stages");
            pipe_check(pipe_revocations>=revoked_before+3, "Pipeline revocation was lost");
            ar=pipe_meta_ar;
            pipe_read(16'h0b00, 48'h6000_0000);
            pipe_check(pipe_meta_ar==ar+1, "Old revoked refill repopulated the cache");
            test_pass_count++;
        end
    endtask

    task test_pipeline_window_and_wrap();
        integer before_window;
        begin
            $display("PIPELINE TEST: FREE window ingress, repeated revocation, slot wraparound");
            pipe_metadata(16'h0c00, 1, 1);
            before_window=pipe_window_entries;
            pipe_mem_delay(10);
            fork
                pipe_batch(160, 0, 16'h0c00);
                begin
                    repeat(24) begin
                        repeat(3) @(posedge aclk);
                        pipe_free(16'h0c00);
                    end
                end
            join
            pipe_check(pipe_window_entries>before_window, "No matching ingress during FREE window");
            pipe_mem_delay(0);
            pipe_read(16'h0c00, 48'h6000_0000);
            test_pass_count++;
        end
    endtask

    task test_pipeline_mixed_and_bursts();
        integer old_ar;
        begin
            $display("PIPELINE TEST: dual-device mixed R/W and FIXED/INCR/WRAP");
            pipe_metadata(16'h0d00, 0, 0);
            pipe_metadata(16'h0d10, 1, 1);
            fork
                pipe_batch(100, 1, 16'h0d00, 0, 0);
                pipe_batch(100, 0, 16'h0d00, 0, 0);
                pipe_batch(100, 1, 16'h0d10, 0, 1);
                pipe_batch(100, 0, 16'h0d10, 0, 1);
            join
            pipe_read(16'h0d00, 48'h6000_0020, 0, 0, 4, XIL_AXI_BURST_TYPE_FIXED);
            pipe_read(16'h0d00, 48'h6000_0020, 0, 0, 4, XIL_AXI_BURST_TYPE_WRAP);
            pipe_free(16'h0d00);
            pipe_metadata(16'h0d00, 0, 0, 48'h6000_0000, 48'h6000_0030);
            pipe_read(16'h0d00, 48'h6000_0020, 3, 0, 2); // crosses DBTE bound, stays inside AXI 4 KiB
            pipe_read(16'h0d00, 48'h6000_0000, 3, 1); // wrong device
            old_ar=pipe_meta_ar;
            pipe_read(0, 48'h6000_0000, 3);
            pipe_check(pipe_meta_ar==old_ar, "Index zero generated a refill");
            disable_checker();
            pipe_read(0, 48'h6000_0000);
            enable_checker();
            test_pass_count++;
        end
    endtask

    task test_pipeline_free_acquisition_race();
        begin
            $display("PIPELINE TEST: FREE versus acquisition, cycle-offset sweep");
            // Exercise FREE before, alongside, and after lookup/refill admission
            // using only legal DMA and MMIO VIP traffic. Exact arrival phases
            // depend on the interconnect; coverage below requires the collisions.
            for (int phase=-12;phase<=12;phase++) begin
                pipe_metadata(16'h0f00, 1, 1);
                fork
                    begin
                        if (phase>0) repeat(phase) @(negedge aclk);
                        pipe_batch(4,0,16'h0f00);
                    end
                    begin
                        if (phase<0) repeat(-phase) @(negedge aclk);
                        pipe_free(16'h0f00);
                    end
                join
                pipe_read(16'h0f00,48'h6000_0000); // new identity after FREE may pass
            end
            pipe_check(pipe_lookup_veto>0 && pipe_refill_veto>0 && pipe_lookup_cancel>0,
                       "Missing FREE coverage at lookup/refill admission or lookup return");
            $display("ACQUISITION FREE: lookup_veto=%0d refill_veto=%0d lookup_cancel=%0d",
                     pipe_lookup_veto,pipe_refill_veto,pipe_lookup_cancel);
            test_pass_count++;
        end
    endtask

    task test_pipeline_regression();
        begin
            master_agent_0.rd_driver.seq_item_port.set_max_item_cnt(2048);
            master_agent_0.wr_driver.seq_item_port.set_max_item_cnt(2048);
            master_agent_1.rd_driver.seq_item_port.set_max_item_cnt(2048);
            master_agent_1.wr_driver.seq_item_port.set_max_item_cnt(2048);
            master_agent_0.set_rd_transaction_depth(128);
            master_agent_0.set_wr_transaction_depth(128);
            master_agent_1.set_rd_transaction_depth(128);
            master_agent_1.set_wr_transaction_depth(128);
            slave_agent.set_rd_transaction_depth(128);
            slave_agent.set_wr_transaction_depth(128);
            free_all();
            for (int i=0;i<4096;i++) slave_agent.mem_model.backdoor_memory_write(
                64'h6000_0000 + i*16, 128'h123456789abcdef0fedcba9876543210);
            test_pipeline_cancel_queue();
            test_pipeline_stalled_free();
            test_pipeline_window_and_wrap();
            test_pipeline_mixed_and_bursts();
            test_pipeline_free_acquisition_race();
            test_pipeline_cache_forwarding();
            test_pipeline_small_cache();
            test_pipeline_pinned_free();
            test_pipeline_pinned_forwarding();
            // Full D/K capacity exceeds the SoC crossbar limits; covered by the targeted supplement.
            test_pipeline_soc_perf();
            repeat(20) @(negedge aclk);
            pipe_check(pipe_accepted==pipe_retired && pipe_issued==pipe_retired,
                       "Request/pipeline did not drain");
            pipe_check(pipe_credit==0 && `DBC.refill.idle && pipe_expected_ar.size()==0 && pipe_expected_aw.size()==0,
                       "Metadata/output did not drain");
            for (int i=0;i<PIPE_D;i++) pipe_check(!pipe_live[i] && pipe_owner[i]==0, "Live slot/owner after drain");
            pipe_check(pipe_lookup_pending<0 && pipe_refill_pending<0, "Pending reservation after drain");
            pipe_check(pipe_lookup_local_cancel>0 && pipe_refill_local_cancel>0 && pipe_reserve_free>0 && pipe_lookup_consecutive>0,
                       "Missing reservation cancellation/same-cycle FREE/consecutive dispatch coverage");
            pipe_check(pipe_copies>0 && pipe_copy_revoked>0, "Missing private copy/revoked-copy coverage");
            pipe_check(pipe_complete_slot<0 && pipe_completions==pipe_meta_done,
                       "Delayed completions did not drain exactly once");
            $display("REFILL COMPLETE: applied=%0d free=%0d consecutive=%0d",
                pipe_completions,pipe_complete_free,pipe_complete_consecutive);
            $display("REFILL COPY: writes=%0d before_done=%0d revoked=%0d parallel_cancel=%0d",
                pipe_copies,pipe_copy_wait,pipe_copy_revoked,pipe_copy_parallel_cancel);
            $display("RESERVATION: lookup=%0d refill=%0d lookup_cancel=%0d refill_cancel=%0d reserve_free=%0d pending_stall=%0d consecutive_lookup=%0d",
                pipe_lookup_reservations,pipe_refill_reservations,pipe_lookup_local_cancel,pipe_refill_local_cancel,
                pipe_reserve_free,pipe_pending_stall,pipe_lookup_consecutive);
            $display("PIPELINE SUMMARY: D=%0d accepted=%0d issue=%0d retire=%0d meta_ar=%0d meta_done=%0d cancel_bus=%0d cancel_queue=%0d revoked=%0d window_ingress=%0d max_credit=%0d max_occupancy=%0d full_cycles=%0d stalls=%0d/%0d/%0d free_stages=%0d/%0d/%0d commit_free=%0d",
                PIPE_D,pipe_accepted,pipe_issued,pipe_retired,pipe_meta_ar,pipe_meta_done,pipe_cancel_bus,pipe_cancel_queue,
                pipe_revocations,pipe_window_entries,pipe_max_credit,pipe_max_occupancy,pipe_full,
                pipe_stall[0],pipe_stall[1],pipe_stall[2],pipe_p0_free,pipe_p1_free,pipe_p2_free,pipe_commit_free);
        end
    endtask

    task test_pipeline_small_cache();
        integer ar, cold, churn, alias_misses, spread_misses;
        bit [15:0] normal_index, alias_index;
        begin
            $display("PIPELINE TEST: 32 pinned rows, ordinary contention and independent banks");
            free_all();
            ar=pipe_meta_ar;
            for (int i=0;i<32;i++) begin
                pipe_metadata(16'hffe0+i,0,1,48'h6000_0000+i*256,48'h6000_0100+i*256);
                pipe_read(16'hffe0+i,48'h6000_0000+i*256);
            end
            cold=pipe_meta_ar-ar;
            pipe_check(cold==32, "Pinned cold fill must fetch each of the 32 identities once");
            // Churn the normal rows with the same low bits as every pinned index.
            // All four normal identities per row have different tags.
            ar=pipe_meta_ar;
            for (int phase=1;phase<=4;phase++) begin
                for (int i=0;i<32;i++) begin
                    normal_index=(phase<<PIPE_CACHE_BITS) | ((16'hffe0+i) & ((1<<PIPE_CACHE_BITS)-1));
                    pipe_metadata(normal_index,0,0,48'h6000_4000,48'h6000_5000);
                    pipe_read(normal_index,48'h6000_4000,0,0);
                    pipe_read(16'hffe0+i,48'h6000_0000+i*256);
                end
            end
            churn=pipe_meta_ar-ar;
            pipe_check(churn==128, "Normal replacements evicted pinned entries or normal tags were ignored");
            // Last ordinary index is adjacent to the pinned interval but does
            // not alias its last row, even though the low five bits are equal.
            pipe_metadata(16'hffdf,0,0,48'h6000_4000,48'h6000_5000);
            pipe_read(16'hffdf,48'h6000_4000,0,0);
            ar=pipe_meta_ar;
            pipe_read(16'hffff,48'h6000_1f00);
            pipe_check(pipe_meta_ar==ar, "Ordinary/pinned boundary overlaps");
            // A serialized alternating stream deliberately collides, even with
            // only two live identities. This is a directed case, not a workload miss rate.
            normal_index=16'h0101;
            alias_index=normal_index ^ (1<<PIPE_CACHE_BITS);
            pipe_metadata(normal_index,0,1);
            pipe_metadata(alias_index,0,1);
            pipe_free(normal_index);
            pipe_free(alias_index);
            ar=pipe_meta_ar;
            for (int i=0;i<16;i++) begin
                pipe_read(normal_index,48'h6000_0000);
                pipe_read(alias_index,48'h6000_0000);
            end
            alias_misses=pipe_meta_ar-ar;
            pipe_check(alias_misses==32, "Direct-mapped alias stream should miss on every access");
            // FREE of an absent alias must not invalidate the resident tag.
            pipe_free(normal_index);
            ar=pipe_meta_ar;
            pipe_read(alias_index,48'h6000_0000);
            pipe_check(pipe_meta_ar==ar, "FREE invalidated a different normal tag");
            pipe_metadata(normal_index+1,0,1);
            pipe_free(normal_index);
            pipe_free(normal_index+1);
            ar=pipe_meta_ar;
            for (int i=0;i<16;i++) begin
                pipe_read(normal_index,48'h6000_0000);
                pipe_read(normal_index+1,48'h6000_0000);
            end
            spread_misses=pipe_meta_ar-ar;
            pipe_check(spread_misses==2, "Nonconflicting identities should miss only when cold");
            free_all();
            ar=pipe_meta_ar;
            for (int i=0;i<32;i++) pipe_read(16'hffe0+i,48'h6000_0000+i*256);
            pipe_read(normal_index,48'h6000_0000);
            pipe_check(pipe_meta_ar==ar+33, "Clear-all failed to invalidate both banks");
            $display("PINNED CACHE: cold=%0d ordinary_churn_refills=%0d pinned_churn_refills=0 clear_all_refills=33",cold,churn);
            $display("CACHE CONTENTION: alternating_alias_refills=%0d/32 distinct_row_refills=%0d/32",alias_misses,spread_misses);
            test_pass_count++;
        end
    endtask

    task test_pipeline_pinned_free();
        integer ar, cancelled;
        bit [15:0] normal_index;
        begin
            $display("PIPELINE TEST: pinned FREE, reuse, late refill cancellation and NC");
            normal_index=(1<<PIPE_CACHE_BITS) | (16'hffe0 & ((1<<PIPE_CACHE_BITS)-1));
            pipe_metadata(normal_index,0,1);
            pipe_read(normal_index,48'h6000_0000);
            pipe_free(normal_index);
            ar=pipe_meta_ar;
            pipe_read(16'hffe0,48'h6000_0000);
            pipe_check(pipe_meta_ar==ar, "Normal FREE invalidated the pinned bank");
            pipe_read(normal_index,48'h6000_0000);
            pipe_metadata(16'hffe0,0,1,48'h6000_0000,48'h6000_0100,0);
            pipe_free(16'hffe0);
            ar=pipe_meta_ar;
            pipe_read(normal_index,48'h6000_0000);
            pipe_read(16'hffe1,48'h6000_0100);
            pipe_check(pipe_meta_ar==ar, "Pinned FREE invalidated another identity");
            pipe_read(16'hffe0,48'h6000_0000,3);
            pipe_check(pipe_meta_ar==ar+1, "Freed pinned metadata remained cached");
            pipe_metadata(16'hffe0,0,1,48'h6000_4000,48'h6000_4100);
            pipe_read(16'hffe0,48'h6000_4000);
            ar=pipe_meta_ar;
            pipe_read(16'hffe0,48'h6000_0000,3);
            pipe_read(16'hffe0,48'h6000_4000,3,0);
            pipe_check(pipe_meta_ar==ar, "Reused pinned identity was not cached");

            pipe_free(16'hffff);
            pipe_metadata(16'hffff,0,1);
            pipe_mem_delay(200);
            ar=pipe_meta_ar; cancelled=pipe_cancel_bus;
            fork
                pipe_read(16'hffff,48'h6000_0000,3);
                begin
                    wait(pipe_meta_ar>ar);
                    pipe_metadata(16'hffff,0,1,48'h6000_0000,48'h6001_0000,0);
                    pipe_free(16'hffff);
                end
            join
            pipe_mem_delay(0);
            pipe_check(pipe_cancel_bus==cancelled+1, "Pinned bus-owned refill did not cancel");
            ar=pipe_meta_ar;
            pipe_read(16'hffff,48'h6000_0000,3);
            pipe_check(pipe_meta_ar==ar+1, "Late revoked refill repopulated pinned bank");
            pipe_metadata(16'hffff,1,1);
            ar=pipe_meta_ar;
            pipe_read(16'hffff,48'h6000_0000);
            pipe_read(16'hffff,48'h6000_0000);
            pipe_check(pipe_meta_ar==ar+2, "NC metadata installed in pinned bank");
            $display("PINNED CACHE: exact_free/isolation/reuse/bounds/device/cancel/NC passed");
            test_pass_count++;
        end
    endtask

    task test_pipeline_pinned_forwarding();
        bit [15:0] normal_index;
        integer pinned_before, cross_before;
        begin
            $display("PIPELINE TEST: pinned forwarding and cross-bank simultaneous accesses");
            normal_index=(1<<PIPE_CACHE_BITS) | (16'hffe0 & ((1<<PIPE_CACHE_BITS)-1));
            pipe_metadata(16'hffe0,0,1,48'h6000_0000,48'h6000_1000);
            pipe_metadata(normal_index,0,0,48'h6000_2000,48'h6000_3000);
            pinned_before=pipe_forward_pinned; cross_before=pipe_cross_bank;
            for (int phase=0;phase<64;phase++) begin
                pipe_free(16'hffe0);
                pipe_free(normal_index);
                pipe_mem_delay(phase%4);
                fork
                    begin
                        for (int i=0;i<16;i++) begin
                            fork
                                pipe_read(16'hffe0,48'h6000_0000);
                            join_none
                        end
                        wait fork;
                    end
                    begin
                        repeat(phase%32) @(negedge aclk);
                        for (int i=0;i<16;i++) begin
                            fork
                                begin
                                    if (phase>=32) pipe_read(normal_index,48'h6000_2000,0,0);
                                    else pipe_read(16'hffe0,48'h6000_0000);
                                end
                            join_none
                        end
                        wait fork;
                    end
                join
            end
            pipe_mem_delay(0);
            pipe_check(pipe_forward_pinned>pinned_before && pipe_cross_bank>cross_before,
                       "Missing pinned forwarding or same-row-number cross-bank coverage");
            $display("PINNED CACHE: same_index_forward=%0d cross_bank_same_low_bits=%0d",
                pipe_forward_pinned-pinned_before,pipe_cross_bank-cross_before);
            test_pass_count++;
        end
    endtask

    task test_pipeline_cache_forwarding();
        begin
            $display("PIPELINE TEST: simultaneous cache lookup/fill, matching and different tags");
            // These indices share a cache row in the supported 1024/4096 tests.
            // Distinct bounds make a stale/wrong data selection externally visible.
            pipe_metadata(16'h1200,0,1,48'h6000_0000,48'h6000_1000);
            pipe_metadata(16'h2200,0,0,48'h6000_2000,48'h6000_3000);
            for (int phase=0;phase<64;phase++) begin
                pipe_free(16'h1200);
                pipe_free(16'h2200);
                pipe_mem_delay(phase%4);
                fork
                    begin
                        for (int i=0;i<16;i++) begin
                            fork
                                pipe_read(16'h1200,48'h6000_0000);
                            join_none
                        end
                        wait fork;
                    end
                    begin
                        repeat(phase%32) @(negedge aclk);
                        for (int i=0;i<16;i++) begin
                            fork
                                begin
                                    if (phase>=32) pipe_read(16'h2200,48'h6000_2000,0,0);
                                    else pipe_read(16'h1200,48'h6000_0000);
                                end
                            join_none
                        end
                        wait fork;
                    end
                join
            end
            pipe_mem_delay(0);
            $display("CACHE FORWARD: same_index=%0d different_tag=%0d fill_only=%0d fill_other_row=%0d",
                     pipe_forward_hit,pipe_forward_alias,pipe_fill_only,pipe_fill_other);
            pipe_check(pipe_forward_hit>0 && pipe_forward_alias>0 && pipe_fill_only>0 && pipe_fill_other>0,
                       "Missing cache forwarding or non-forwarding fill coverage");
            test_pass_count++;
        end
    endtask

    task test_pipeline_soc_perf();
        integer limits[5] = '{1,8,32,48,64};
        integer issue_start, retire_start, ar_start, aw_start, accepted_start;
        bit [31:0] caps;
        begin
            $display("PIPELINE TEST: SoC hot-cache/NC K scan (shared VIP memory)");
            ctrl_agent.AXI4LITE_READ_BURST(reg_base+32'h44,0,caps,resp);
            for (int cached=0;cached<2;cached++) begin
                for (int ki=0;ki<5;ki++) begin
                    if (limits[ki] <= caps[31:16]) begin
                        pipe_free(16'h0e00);
                        pipe_metadata(16'h0e00, !cached, 1);
                        ctrl_agent.AXI4LITE_WRITE_BURST(reg_base+32'h40,0,limits[ki],resp);
                        pipe_check(resp==0, "Idle K update failed");
                        pipe_read(16'h0e00,48'h6000_0000);
                        pipe_mem_delay(8);
                        fork
                            pipe_batch(600,0,16'h0e00,0);
                            begin
                                // Fixed, cycle-based window; snapshots are taken
                                // at the same edge, without MMIO sampling skew.
                                repeat(100) @(negedge aclk);
                                accepted_start=pipe_accepted;
                                issue_start=pipe_issued;
                                retire_start=pipe_retired;
                                ar_start=pipe_output_ar;
                                aw_start=pipe_output_aw;
                                repeat(500) @(negedge aclk);
                                $display("SOC PERF: cached=%0d K=%0d D=%0d warmup=100 window=500 memory_beat_gap=8 accepted=%0d issue=%0d retire=%0d output_ar=%0d output_aw=%0d output_per_cycle=%f",
                                    cached,limits[ki],PIPE_D,pipe_accepted-accepted_start,pipe_issued-issue_start,
                                    pipe_retired-retire_start,pipe_output_ar-ar_start,pipe_output_aw-aw_start,
                                    real'(pipe_output_ar-ar_start+pipe_output_aw-aw_start)/500.0);
                            end
                        join
                        pipe_mem_delay(0);
                        pipe_check(pipe_credit==0 && pipe_accepted==pipe_retired,"Perf batch failed to drain");
                    end
                end
            end
            ctrl_agent.AXI4LITE_WRITE_BURST(reg_base+32'h40,0,32,resp);
            test_pass_count++;
        end
    endtask
