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

import com.health.openscale.core.data.ActivityLevel
import com.health.openscale.core.data.GenderType
import kotlin.math.roundToInt

/**
 * Body-composition helper for Senhe/Vitafit scales that only expose weight + impedance.
 *
 * Reverse-engineered from Vitafit's bundled `libSenHe_BodyFat.so`.
 */
data class SenheBodyCompositionLib(
    val gender: GenderType,
    val age: Int,
    val activityLevel: ActivityLevel,
    val weightKg: Float,
    val heightCm: Float,
    val impedanceOhm: Float,
) {
    companion object {
        const val MIN_AGE_YEARS = 0
        const val MIN_HEIGHT_CM = 50f
        const val MAX_HEIGHT_CM = 220f
        const val MIN_WEIGHT_KG = 10f
        const val MAX_WEIGHT_KG = 200f
        const val MIN_IMPEDANCE_OHM = 200
        const val MAX_IMPEDANCE_OHM = 1200
        const val MAX_AGE_YEARS = 99
    }

    private val profile = Profile.forUser(gender, activityLevel)

    private val weight = weightKg.toDouble()
    private val height = heightCm.toDouble()
    private val impedance = impedanceOhm.toDouble()

    val isBodyCompositionSupported: Boolean =
        age in MIN_AGE_YEARS..MAX_AGE_YEARS &&
            weightKg in MIN_WEIGHT_KG..MAX_WEIGHT_KG &&
            heightCm in MIN_HEIGHT_CM..MAX_HEIGHT_CM &&
            impedanceOhm in MIN_IMPEDANCE_OHM.toFloat()..MAX_IMPEDANCE_OHM.toFloat()

    val boneMassKg: Float by lazy { boneMassKgDouble.toFloat() }
    val muscleMassKg: Float by lazy { muscleMassKgDouble.toFloat() }
    val waterMassKg: Float by lazy { waterMassKgDouble.toFloat() }
    val proteinMassKg: Float by lazy { proteinMassKgDouble.toFloat() }
    val skeletalMuscleMassKg: Float by lazy { skeletalMuscleMassKgDouble.toFloat() }
    val fatMassKg: Float by lazy { fatMassKgDouble.toFloat() }
    val subcutaneousFatMassKg: Float by lazy { subcutaneousFatMassKgDouble.toFloat() }
    val fatFreeMassKg: Float by lazy { fatFreeMassKgDouble.toFloat() }
    val desirableWeightKg: Float by lazy { desirableWeightKgDouble.toFloat() }

    val fatPercentage: Float by lazy { percentageOf(fatMassKgDouble) }
    val subcutaneousFatPercentage: Float by lazy { percentageOf(subcutaneousFatMassKgDouble) }
    val waterPercentage: Float by lazy { percentageOf(waterMassKgDouble) }
    val muscleMassPercentage: Float by lazy { percentageOf(muscleMassKgDouble) }
    val skeletalMusclePercentage: Float by lazy { percentageOf(skeletalMuscleMassKgDouble) }
    val proteinPercentage: Float by lazy { percentageOf(proteinMassKgDouble) }

    val visceralFat: Float by lazy {
        if (!isBodyCompositionSupported) {
            0f
        } else {
            clamp(
                (
                    (age * profile.visceralAgeFactor) +
                        (height * height * profile.visceralHeightSquaredFactor) +
                        (weight * profile.visceralWeightFactor) +
                        profile.visceralOffset
                    ) / profile.visceralDivisor,
                1.0,
                60.0
            ).roundToInt().toFloat()
        }
    }

    val basalMetabolicRate: Float by lazy {
        if (!isBodyCompositionSupported) {
            0f
        } else {
            (
                ((muscleMassKgDouble * profile.basalMetabolicRateFactor) + 370.0) /
                    profile.basalMetabolicRateDivisor
                ).roundToInt().toFloat()
        }
    }

    val bodyAge: Float by lazy {
        if (!isBodyCompositionSupported) {
            0f
        } else {
            val fatRatio = bodyFatRatioDouble
            var estimate = age.toDouble() + when {
                fatRatio < 0.25 -> ((fatRatio * 100.0) - 25.0) / 2.05
                fatRatio < 0.26 || fatRatio > 0.32 -> ((fatRatio * 100.0) - 25.0) / 4.1
                else -> ((fatRatio * 100.0) - 25.0) / 3.2
            } + ((profile.bodyAgeReferenceBmr - basalMetabolicRate.toDouble()) / 390.0)

            estimate /= profile.bodyAgeDivisor

            val distance = kotlin.math.abs(estimate - age.toDouble())
            if (distance >= 3.0) {
                val adjustment = ((distance - 3.0) * 5.0) / 10.0
                estimate += if (estimate <= age.toDouble()) adjustment else -adjustment
            }

            val clamped = clamp(estimate, 6.0, 99.0)
            if (profile.bodyAgeRoundsToNearest) clamped.roundToInt().toFloat() else clamped.toLong().toFloat()
        }
    }

    val bodyScore: Float by lazy {
        if (!isBodyCompositionSupported) {
            0f
        } else {
            val bmiComponent = if (bodyMassIndexDouble >= profile.bodyScoreReferenceBmi) {
                (profile.bodyScoreReferenceBmi - bodyMassIndexDouble) * profile.bodyScoreHighBmiFactor
            } else {
                (profile.bodyScoreReferenceBmi - bodyMassIndexDouble) * profile.bodyScoreLowBmiFactor
            }

            var score = bmiComponent + 87.0
            val bmrDelta = profile.bodyScoreReferenceBmr - basalMetabolicRate.toDouble()
            val bmrFactor =
                if (basalMetabolicRate.toDouble() >= profile.bodyScoreReferenceBmr) {
                    profile.bodyScoreHighBmrFactor
                } else {
                    profile.bodyScoreLowBmrFactor
                }

            score = (score * 0.95) + ((bmrDelta * bmrFactor) + 100.0) * profile.bodyScoreBlendFactor
            if (score < 0.0) {
                score = 0.0
            }
            if (score > 100.0) {
                score = if (profile.bodyScoreOverflowZero) 0.0 else 100.0
            }
            score.roundToInt().toFloat()
        }
    }

    private val boneMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            clamp(
                (
                    (age * profile.boneAgeFactor) +
                        (height * profile.boneHeightFactor) +
                        (weight * profile.boneWeightFactor) -
                        profile.boneOffset
                    ) / profile.boneDivisor,
                0.5,
                8.0
            )
        }
    }

    private val muscleMassKgRawDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            (
                (weight * profile.muscleWeightFactor) -
                    (age * profile.muscleAgeFactor) -
                    (impedance * profile.muscleImpedanceFactor) +
                    (height * height * profile.muscleHeightSquaredFactor) +
                    (boneMassKgDouble * profile.muscleBoneFactor) +
                    profile.muscleOffset
                ) / profile.muscleDivisor
        }
    }

    private val muscleMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            clamp(
                muscleMassKgRawDouble,
                (weight * 0.25) - boneMassKgDouble,
                (weight * 0.95) - boneMassKgDouble
            )
        }
    }

    private val waterMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            val muscleForWater = if (profile.waterUsesRawMuscle) muscleMassKgRawDouble else muscleMassKgDouble
            clamp(
                if (muscleForWater * profile.waterFactor < weight * profile.waterLowerCompareFactor) {
                    weight * profile.waterLowerFloorFactor
                } else {
                    muscleForWater * profile.waterFactor
                },
                0.0,
                weight * profile.waterUpperFactor
            )
        }
    }

    private val fatMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            clamp(
                weight - muscleMassKgDouble - boneMassKgDouble,
                weight * 0.05,
                weight * 0.75
            )
        }
    }

    private val proteinMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            muscleMassKgDouble - waterMassKgDouble
        }
    }

    private val skeletalMuscleMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            muscleMassKgDouble * profile.skeletalMuscleFactor
        }
    }

    private val subcutaneousFatMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            fatMassKgDouble * 0.67
        }
    }

    private val fatFreeMassKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            weight - fatMassKgDouble
        }
    }

    private val desirableWeightKgDouble: Double by lazy {
        if (!isBodyCompositionSupported) {
            0.0
        } else {
            (height - profile.desirableWeightHeightOffset) * profile.desirableWeightFactor
        }
    }

    private val bodyFatRatioDouble: Double by lazy {
        if (!isBodyCompositionSupported || weight <= 0.0) {
            0.0
        } else {
            fatMassKgDouble / weight
        }
    }

    private val bodyMassIndexDouble: Double by lazy {
        if (!isBodyCompositionSupported || height <= 0.0) {
            0.0
        } else {
            weight / ((height / 100.0) * (height / 100.0))
        }
    }

    private fun percentageOf(massKg: Double): Float {
        if (!isBodyCompositionSupported || weight <= 0.0) {
            return 0f
        }
        return ((massKg / weight) * 100.0).toFloat()
    }

    private fun clamp(value: Double, min: Double, max: Double): Double {
        return value.coerceIn(min, max)
    }

    private data class Profile(
        val boneAgeFactor: Double,
        val boneHeightFactor: Double,
        val boneWeightFactor: Double,
        val boneOffset: Double,
        val boneDivisor: Double,
        val muscleWeightFactor: Double,
        val muscleAgeFactor: Double,
        val muscleImpedanceFactor: Double,
        val muscleHeightSquaredFactor: Double,
        val muscleBoneFactor: Double,
        val muscleOffset: Double,
        val muscleDivisor: Double,
        val waterFactor: Double,
        val waterLowerCompareFactor: Double,
        val waterLowerFloorFactor: Double,
        val waterUpperFactor: Double,
        val waterUsesRawMuscle: Boolean,
        val basalMetabolicRateFactor: Double,
        val basalMetabolicRateDivisor: Double,
        val visceralAgeFactor: Double,
        val visceralHeightSquaredFactor: Double,
        val visceralWeightFactor: Double,
        val visceralOffset: Double,
        val visceralDivisor: Double,
        val skeletalMuscleFactor: Double,
        val desirableWeightHeightOffset: Double,
        val desirableWeightFactor: Double,
        val bodyAgeReferenceBmr: Double,
        val bodyAgeDivisor: Double,
        val bodyAgeRoundsToNearest: Boolean,
        val bodyScoreReferenceBmi: Double,
        val bodyScoreHighBmiFactor: Double,
        val bodyScoreLowBmiFactor: Double,
        val bodyScoreReferenceBmr: Double,
        val bodyScoreHighBmrFactor: Double,
        val bodyScoreLowBmrFactor: Double,
        val bodyScoreBlendFactor: Double,
        val bodyScoreOverflowZero: Boolean,
    ) {
        companion object {
            fun forUser(gender: GenderType, activityLevel: ActivityLevel): Profile {
                val athlete = activityLevel == ActivityLevel.HEAVY || activityLevel == ActivityLevel.EXTREME
                return when {
                    gender == GenderType.MALE && !athlete -> Profile(
                        boneAgeFactor = 0.002,
                        boneHeightFactor = 0.0154,
                        boneWeightFactor = 0.0155,
                        boneOffset = 0.9253,
                        boneDivisor = 1.0,
                        muscleWeightFactor = 0.37776,
                        muscleAgeFactor = 0.008446,
                        muscleImpedanceFactor = 0.0019619,
                        muscleHeightSquaredFactor = 0.000853,
                        muscleBoneFactor = 0.110402,
                        muscleOffset = 1.300029,
                        muscleDivisor = 1.0,
                        waterFactor = 0.7133,
                        waterLowerCompareFactor = 0.3,
                        waterLowerFloorFactor = 0.3,
                        waterUpperFactor = 0.75,
                        waterUsesRawMuscle = false,
                        basalMetabolicRateFactor = 21.37,
                        basalMetabolicRateDivisor = 1.0,
                        visceralAgeFactor = 0.1456,
                        visceralHeightSquaredFactor = -0.0012,
                        visceralWeightFactor = 0.4758,
                        visceralOffset = 5.6141,
                        visceralDivisor = 1.0,
                        skeletalMuscleFactor = 0.595,
                        desirableWeightHeightOffset = 80.0,
                        desirableWeightFactor = 0.7,
                        bodyAgeReferenceBmr = 1500.0,
                        bodyAgeDivisor = 1.0,
                        bodyAgeRoundsToNearest = false,
                        bodyScoreReferenceBmi = 21.5,
                        bodyScoreHighBmiFactor = 3.3,
                        bodyScoreLowBmiFactor = -8.3,
                        bodyScoreReferenceBmr = 1500.0,
                        bodyScoreHighBmrFactor = 0.1,
                        bodyScoreLowBmrFactor = -0.11,
                        bodyScoreBlendFactor = 0.1,
                        bodyScoreOverflowZero = false
                    )

                    gender == GenderType.MALE -> Profile(
                        boneAgeFactor = 0.002,
                        boneHeightFactor = 0.0154,
                        boneWeightFactor = 0.0155,
                        boneOffset = 0.9253,
                        boneDivisor = 0.93,
                        muscleWeightFactor = 0.37776,
                        muscleAgeFactor = 0.008446,
                        muscleImpedanceFactor = 0.0019619,
                        muscleHeightSquaredFactor = 0.000853,
                        muscleBoneFactor = 0.110402,
                        muscleOffset = 1.300029,
                        muscleDivisor = 0.923,
                        waterFactor = 0.6583759000000001,
                        waterLowerCompareFactor = 0.3,
                        waterLowerFloorFactor = 0.3,
                        waterUpperFactor = 0.75,
                        waterUsesRawMuscle = true,
                        basalMetabolicRateFactor = 21.37,
                        basalMetabolicRateDivisor = 0.923,
                        visceralAgeFactor = 0.1456,
                        visceralHeightSquaredFactor = -0.0012,
                        visceralWeightFactor = 0.4758,
                        visceralOffset = 5.6141,
                        visceralDivisor = 1.18,
                        skeletalMuscleFactor = 0.595,
                        desirableWeightHeightOffset = 80.0,
                        desirableWeightFactor = 0.7,
                        bodyAgeReferenceBmr = 1500.0,
                        bodyAgeDivisor = 1.27,
                        bodyAgeRoundsToNearest = false,
                        bodyScoreReferenceBmi = 21.5,
                        bodyScoreHighBmiFactor = 3.3,
                        bodyScoreLowBmiFactor = -8.3,
                        bodyScoreReferenceBmr = 1500.0,
                        bodyScoreHighBmrFactor = 0.1,
                        bodyScoreLowBmrFactor = -0.11,
                        bodyScoreBlendFactor = 0.1,
                        bodyScoreOverflowZero = false
                    )

                    gender == GenderType.FEMALE && !athlete -> Profile(
                        boneAgeFactor = 0.0007,
                        boneHeightFactor = 0.0324,
                        boneWeightFactor = 0.0114,
                        boneOffset = 3.274,
                        boneDivisor = 1.0,
                        muscleWeightFactor = 0.358478,
                        muscleAgeFactor = 0.007998,
                        muscleImpedanceFactor = 0.0018561,
                        muscleHeightSquaredFactor = 0.000779,
                        muscleBoneFactor = 0.0869,
                        muscleOffset = -1.374156,
                        muscleDivisor = 1.0,
                        waterFactor = 0.7759,
                        waterLowerCompareFactor = 0.3,
                        waterLowerFloorFactor = 0.35,
                        waterUpperFactor = 0.75,
                        waterUsesRawMuscle = false,
                        basalMetabolicRateFactor = 22.39,
                        basalMetabolicRateDivisor = 1.0,
                        visceralAgeFactor = 0.0595,
                        visceralHeightSquaredFactor = -0.001,
                        visceralWeightFactor = 0.4111,
                        visceralOffset = 4.2008,
                        visceralDivisor = 1.0,
                        skeletalMuscleFactor = 0.575,
                        desirableWeightHeightOffset = 70.0,
                        desirableWeightFactor = 0.6,
                        bodyAgeReferenceBmr = 1200.0,
                        bodyAgeDivisor = 1.0,
                        bodyAgeRoundsToNearest = true,
                        bodyScoreReferenceBmi = 22.0,
                        bodyScoreHighBmiFactor = 2.5,
                        bodyScoreLowBmiFactor = -5.0,
                        bodyScoreReferenceBmr = 1650.0,
                        bodyScoreHighBmrFactor = 0.16,
                        bodyScoreLowBmrFactor = -0.26,
                        bodyScoreBlendFactor = 0.05,
                        bodyScoreOverflowZero = true
                    )

                    else -> Profile(
                        boneAgeFactor = 0.0007,
                        boneHeightFactor = 0.0324,
                        boneWeightFactor = 0.0114,
                        boneOffset = 3.274,
                        boneDivisor = 0.941,
                        muscleWeightFactor = 0.358478,
                        muscleAgeFactor = 0.007998,
                        muscleImpedanceFactor = 0.0018561,
                        muscleHeightSquaredFactor = 0.000779,
                        muscleBoneFactor = 0.0869,
                        muscleOffset = -1.374156,
                        muscleDivisor = 0.96,
                        waterFactor = 0.744864,
                        waterLowerCompareFactor = 0.3,
                        waterLowerFloorFactor = 0.35,
                        waterUpperFactor = 0.75,
                        waterUsesRawMuscle = true,
                        basalMetabolicRateFactor = 22.39,
                        basalMetabolicRateDivisor = 0.97,
                        visceralAgeFactor = 0.0595,
                        visceralHeightSquaredFactor = -0.001,
                        visceralWeightFactor = 0.4111,
                        visceralOffset = 4.2008,
                        visceralDivisor = 1.087,
                        skeletalMuscleFactor = 0.575,
                        desirableWeightHeightOffset = 70.0,
                        desirableWeightFactor = 0.6,
                        bodyAgeReferenceBmr = 1200.0,
                        bodyAgeDivisor = 1.099,
                        bodyAgeRoundsToNearest = true,
                        bodyScoreReferenceBmi = 22.0,
                        bodyScoreHighBmiFactor = 2.5,
                        bodyScoreLowBmiFactor = -5.0,
                        bodyScoreReferenceBmr = 1650.0,
                        bodyScoreHighBmrFactor = 0.16,
                        bodyScoreLowBmrFactor = -0.26,
                        bodyScoreBlendFactor = 0.05,
                        bodyScoreOverflowZero = true
                    )
                }
            }
        }
    }
}
