package com.dika.voice.tts.online

import org.junit.Assert.assertEquals
import org.junit.Test

/** Vectors generated with rany2/edge-tts `drm.generate_sec_ms_gec_v2(unix_timestamp)`. */
class EdgeTtsDrmTest {

    @Test
    fun `v2 token matches upstream at fixed timestamps`() {
        assertEquals(
            "52BC7A17B50DFEC9-28C4394775C8751CD2F6859C030C06DB1489ACAB3B3A7651831FC26895177ED6",
            EdgeTtsDrm.generateSecMsGec(0L),
        )
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            EdgeTtsDrm.generateSecMsGec(1_700_000_000L),
        )
        assertEquals(
            "E34A083DE9C21528-206EE26E9122C0E7BCAC71A0308AF76C228639BE8FC3CF947FB2F5A7D6D73292",
            EdgeTtsDrm.generateSecMsGec(1_798_000_000L),
        )
    }

    @Test
    fun `token is stable within a five minute bucket`() {
        val base = 1_699_999_800L // a multiple of 300 above the Windows epoch
        assertEquals(EdgeTtsDrm.generateSecMsGec(base), EdgeTtsDrm.generateSecMsGec(base + 299L))
    }
}
