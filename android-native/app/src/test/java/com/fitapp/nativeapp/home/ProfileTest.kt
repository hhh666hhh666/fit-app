package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class ProfileTest {
    @Test fun quotaUsesBinaryUnitsAndNoRedundantDecimals() {
        assertEquals("—",byteLabel(null))
        assertEquals("0 B",byteLabel(0))
        assertEquals("1.5 KB",byteLabel(1536))
        assertEquals("20 GB",byteLabel(20L*1024*1024*1024))
    }
    @Test fun absentStrengthVolumeIsNotShownAsZero() {
        assertEquals("—",volumeLabel(0.0))
        assertEquals("—",volumeLabel(null))
        assertEquals("1,024",volumeLabel(1023.51))
    }
    @Test fun noTokenAndUnusedTokenAreDifferent() {
        assertEquals("未生成",tokenLabel(json("exists" to false)))
        assertEquals("尚未使用",tokenLabel(json("exists" to true)))
        assertEquals("12月20日 07:02 用过",tokenLabel(json("exists" to true,"lastUsedAt" to "2026-12-20T07:02:15")))
    }
}
