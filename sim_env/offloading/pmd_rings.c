/* Exercise the ARM64 PMD on RAM rings. No physical PCI or VFIO access. */
#include <rte_eal.h>
#include <rte_mbuf.h>
#include <rte_pci.h>
#include <ethdev_driver.h>
#include <rte_security_driver.h>
#include "base/ixgbe_api.h"
#include "ixgbe_ethdev.h"
#include "ixgbe_rxtx.h"

#if !defined(RTE_IXGBE_OFFLOADING) || defined(RTE_ENABLE_DBCHECKER)
#error "Build offloading board first"
#endif

#define REQUIRE(condition) do { if (!(condition)) \
	rte_exit(EXIT_FAILURE, "failed at line %d: %s\n", __LINE__, #condition); } while (0)

enum { N = 64, BATCH = 3 };
static union ixgbe_adv_tx_desc tx_ring[N];
static union ixgbe_adv_rx_desc rx_ring[N];
static struct ci_tx_entry tx_sw[N];
static struct ci_rx_entry rx_sw[N];
static uint32_t tdt, rdt;

int
main(int argc, char **argv)
{
	const unsigned lengths[BATCH] = {64, 512, 1500};
	struct rte_mbuf *tx[BATCH], *rx[BATCH];
	struct ci_tx_queue tq = {
		.ixgbe_tx_ring = tx_ring, .sw_ring = tx_sw, .qtx_tail = (uint8_t *)&tdt,
		.nb_tx_desc = N, .nb_tx_free = N-1, .tx_free_thresh = 32, .tx_rs_thresh = 1
	};
	struct ci_rx_queue rq = {
		.ixgbe_rx_ring = rx_ring, .sw_ring = rx_sw, .qrx_tail = (uint8_t *)&rdt,
		.nb_rx_desc = N, .rx_free_thresh = 8
	};
	REQUIRE(rte_eal_init(argc, argv) >= 0);
	rq.mp = rte_pktmbuf_pool_create("ring-test", 255, 0, 0,
			RTE_MBUF_DEFAULT_BUF_SIZE, SOCKET_ID_ANY);
	REQUIRE(rq.mp);
	REQUIRE(rte_pktmbuf_alloc_bulk(rq.mp, tx, BATCH) == 0);
	for (unsigned i = 0; i < BATCH; i++) {
		REQUIRE(rte_pktmbuf_append(tx[i], lengths[i]));
		tx_sw[i].next_id = i + 1;
		rx_sw[i].mbuf = rte_pktmbuf_alloc(rq.mp);
		REQUIRE(rx_sw[i].mbuf);
		rx_ring[i].wb.upper.status_error = IXGBE_RXDADV_STAT_DD | IXGBE_RXDADV_STAT_EOP;
		rx_ring[i].wb.upper.length = lengths[i];
	}
	REQUIRE(ixgbe_xmit_pkts(&tq, tx, BATCH) == BATCH && tdt == BATCH);
	REQUIRE(ixgbe_recv_pkts(&rq, rx, BATCH) == BATCH && rq.rx_tail == BATCH);

	FILE *f = fopen("pmd-rings.bin", "wb");
	REQUIRE(f);
	for (unsigned i = 0; i < BATCH; i++) {
		REQUIRE(rx[i]->pkt_len == lengths[i] && rx[i] != rx_sw[i].mbuf);
		REQUIRE(rx_ring[i].read.pkt_addr == rte_mbuf_data_iova_default(rx_sw[i].mbuf));
		REQUIRE(tx_ring[i].read.buffer_addr == rte_mbuf_data_iova(tx[i]));
		REQUIRE(fwrite(&rx_ring[i], 16, 1, f) == 1);
		REQUIRE(fwrite(&tx_ring[i], 16, 1, f) == 1);
		rte_pktmbuf_free(rx_sw[i].mbuf);
	}
	REQUIRE(fclose(f) == 0);
	rte_pktmbuf_free_bulk(rx, BATCH);
	rte_pktmbuf_free_bulk(tx, BATCH);
	REQUIRE(rte_mempool_full(rq.mp));
	rte_mempool_free(rq.mp);
	REQUIRE(rte_eal_cleanup() == 0);
	puts("PASS ARM64 ixgbe scalar TX and RX refill");
	return 0;
}
