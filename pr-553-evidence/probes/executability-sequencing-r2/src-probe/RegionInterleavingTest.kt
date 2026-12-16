/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.probe

import org.jetbrains.lincheck.Lincheck
import kotlin.test.Test
import kotlin.test.assertFails

class RegionInterleavingTest {
    private fun scenario(plant: Boolean) {
        Lincheck.runConcurrentTest(5000) {
            val call = ProbeRegion(plant)
            val stale = BooleanArray(1)
            val worker = Thread {
                call.enter()
                call.exit()
                stale[0] = Thread.currentThread().isInterrupted
            }
            val canceller = Thread { call.cancel() }
            worker.start()
            canceller.start()
            worker.join()
            canceller.join()
            check(!stale[0]) { "stale interrupt" }
        }
    }

    @Test
    fun protocolHolds() {
        scenario(plant = false)
    }

    @Test
    fun plantFails() {
        assertFails { scenario(plant = true) }
    }
}
