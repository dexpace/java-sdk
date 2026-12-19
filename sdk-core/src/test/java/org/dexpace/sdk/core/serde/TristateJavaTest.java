/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java callers can fold {@link Tristate} with standard Java lambdas (no Kotlin function
 * types in the signature).
 */
final class TristateJavaTest {
    @Test
    void foldSelectsTheBranchForEachState() {
        List<Tristate<Integer>> states = Arrays.asList(
                Tristate.absent(), Tristate.nullValue(), Tristate.present(7));
        List<String> folded = new ArrayList<>();
        for (Tristate<Integer> state : states) {
            folded.add(state.fold(() -> "absent", () -> "null", value -> "present " + (value + 1)));
        }
        assertEquals(Arrays.asList("absent", "null", "present 8"), folded);
    }
}
