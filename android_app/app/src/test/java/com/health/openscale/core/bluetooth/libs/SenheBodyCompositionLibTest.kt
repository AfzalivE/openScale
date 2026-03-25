/*
 * openScale
 * Copyright (C) 2026 olie.xdev <olie.xdeveloper@googlemail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.health.openscale.core.bluetooth.libs

import com.google.common.truth.Truth.assertThat
import com.health.openscale.core.data.ActivityLevel
import com.health.openscale.core.data.GenderType
import org.junit.Test

class SenheBodyCompositionLibTest {
    private val EPS = 1e-3f

    @Test
    fun regression_standardMaleMatchesVitafitSample() {
        val lib = SenheBodyCompositionLib(
            gender = GenderType.MALE,
            age = 36,
            activityLevel = ActivityLevel.MODERATE,
            weightKg = 73.4f,
            heightCm = 176f,
            impedanceOhm = 554f
        )

        assertThat(lib.isBodyCompositionSupported).isTrue()
        assertThat(lib.boneMassKg).isWithin(EPS).of(2.9948f)
        assertThat(lib.muscleMassKg).isWithin(EPS).of(54.389824f)
        assertThat(lib.waterMassKg).isWithin(EPS).of(38.79626f)
        assertThat(lib.fatMassKg).isWithin(EPS).of(16.015375f)
        assertThat(lib.fatFreeMassKg).isWithin(EPS).of(57.384624f)
        assertThat(lib.fatPercentage).isWithin(EPS).of(21.819313f)
        assertThat(lib.waterPercentage).isWithin(EPS).of(52.85594f)
        assertThat(lib.muscleMassPercentage).isWithin(EPS).of(74.10058f)
        assertThat(lib.visceralFat).isWithin(EPS).of(9f)
        assertThat(lib.basalMetabolicRate).isWithin(EPS).of(1532f)
    }

    @Test
    fun regression_standardFemaleUsesFemaleCoefficients() {
        val lib = SenheBodyCompositionLib(
            gender = GenderType.FEMALE,
            age = 32,
            activityLevel = ActivityLevel.MODERATE,
            weightKg = 60.2f,
            heightCm = 165f,
            impedanceOhm = 620f
        )

        assertThat(lib.isBodyCompositionSupported).isTrue()
        assertThat(lib.boneMassKg).isWithin(EPS).of(2.78068f)
        assertThat(lib.muscleMassKg).isWithin(EPS).of(40.249416f)
        assertThat(lib.waterMassKg).isWithin(EPS).of(31.229523f)
        assertThat(lib.fatMassKg).isWithin(EPS).of(17.169903f)
        assertThat(lib.fatFreeMassKg).isWithin(EPS).of(43.0301f)
        assertThat(lib.fatPercentage).isWithin(EPS).of(28.521433f)
        assertThat(lib.waterPercentage).isWithin(EPS).of(51.876286f)
        assertThat(lib.muscleMassPercentage).isWithin(EPS).of(66.8595f)
        assertThat(lib.visceralFat).isWithin(EPS).of(4f)
        assertThat(lib.basalMetabolicRate).isWithin(EPS).of(1271f)
    }

    @Test
    fun regression_maleAthleteUsesAthleteNormalization() {
        val lib = SenheBodyCompositionLib(
            gender = GenderType.MALE,
            age = 36,
            activityLevel = ActivityLevel.HEAVY,
            weightKg = 73.4f,
            heightCm = 176f,
            impedanceOhm = 554f
        )

        assertThat(lib.isBodyCompositionSupported).isTrue()
        assertThat(lib.boneMassKg).isWithin(EPS).of(3.220215f)
        assertThat(lib.muscleMassKg).isWithin(EPS).of(58.95418f)
        assertThat(lib.waterMassKg).isWithin(EPS).of(38.814014f)
        assertThat(lib.fatMassKg).isWithin(EPS).of(11.225602f)
        assertThat(lib.fatFreeMassKg).isWithin(EPS).of(62.174397f)
        assertThat(lib.fatPercentage).isWithin(EPS).of(15.293736f)
        assertThat(lib.waterPercentage).isWithin(EPS).of(52.880127f)
        assertThat(lib.muscleMassPercentage).isWithin(EPS).of(80.31905f)
        assertThat(lib.visceralFat).isWithin(EPS).of(7f)
        assertThat(lib.basalMetabolicRate).isWithin(EPS).of(1766f)
    }

    @Test
    fun regression_femaleAthleteUsesAthleteNormalization() {
        val lib = SenheBodyCompositionLib(
            gender = GenderType.FEMALE,
            age = 32,
            activityLevel = ActivityLevel.EXTREME,
            weightKg = 60.2f,
            heightCm = 165f,
            impedanceOhm = 620f
        )

        assertThat(lib.isBodyCompositionSupported).isTrue()
        assertThat(lib.boneMassKg).isWithin(EPS).of(2.9550266f)
        assertThat(lib.muscleMassKg).isWithin(EPS).of(41.94226f)
        assertThat(lib.waterMassKg).isWithin(EPS).of(31.241278f)
        assertThat(lib.fatMassKg).isWithin(EPS).of(15.302714f)
        assertThat(lib.fatFreeMassKg).isWithin(EPS).of(44.897285f)
        assertThat(lib.fatPercentage).isWithin(EPS).of(25.419792f)
        assertThat(lib.waterPercentage).isWithin(EPS).of(51.89581f)
        assertThat(lib.muscleMassPercentage).isWithin(EPS).of(69.67153f)
        assertThat(lib.visceralFat).isWithin(EPS).of(3f)
        assertThat(lib.basalMetabolicRate).isWithin(EPS).of(1350f)
    }

    @Test
    fun invalidInputsDisableBodyComposition() {
        val lib = SenheBodyCompositionLib(
            gender = GenderType.MALE,
            age = 36,
            activityLevel = ActivityLevel.MODERATE,
            weightKg = 73.4f,
            heightCm = 176f,
            impedanceOhm = 150f
        )

        assertThat(lib.isBodyCompositionSupported).isFalse()
        assertThat(lib.boneMassKg).isEqualTo(0f)
        assertThat(lib.muscleMassKg).isEqualTo(0f)
        assertThat(lib.waterMassKg).isEqualTo(0f)
        assertThat(lib.fatMassKg).isEqualTo(0f)
        assertThat(lib.fatFreeMassKg).isEqualTo(0f)
        assertThat(lib.fatPercentage).isEqualTo(0f)
        assertThat(lib.waterPercentage).isEqualTo(0f)
        assertThat(lib.muscleMassPercentage).isEqualTo(0f)
        assertThat(lib.visceralFat).isEqualTo(0f)
        assertThat(lib.basalMetabolicRate).isEqualTo(0f)
    }
}
