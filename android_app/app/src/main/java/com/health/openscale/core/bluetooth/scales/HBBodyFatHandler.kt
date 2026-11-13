/*
 * openScale
 * Copyright (C) 2026 openScale contributors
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
package com.health.openscale.core.bluetooth.scales

import com.health.openscale.R
import com.health.openscale.core.bluetooth.data.ScaleMeasurement
import com.health.openscale.core.bluetooth.data.ScaleUser
import com.health.openscale.core.bluetooth.libs.SenheBodyCompositionLib
import com.health.openscale.core.data.Kcal
import com.health.openscale.core.data.Kg
import com.health.openscale.core.data.MeasurementType
import com.health.openscale.core.data.MeasurementTypeIcon
import com.health.openscale.core.data.Ohm
import com.health.openscale.core.data.Percent
import com.health.openscale.core.service.ScannedDeviceInfo
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * HB Body Fat handler.
 *
 * The device uses the same FFF0/FFF1/FFF2 UUID trio as a few other scales, but the
 * wire format is different:
 * - notify on FFF1 with frames like: 5A <len> <ctx> <opcode> ... <xor> AA
 * - write on FFF2 with frames like:  A5 <len> <ctx> <opcode> ... <xor> AA
 *
 * Observed opcodes from the companion app:
 * - 0x33 / 0x44 / 0x17: startup handshake
 * - 0x10: poll current measurement; notifications carry weight
 * - 0x11: notifications carry raw impedance
 *
 * The scale publishes raw weight and impedance only. Body-composition values are derived
 * app-side from the Senhe/Vitafit model bundled by the companion app.
 */
class HBBodyFatHandler : ScaleDeviceHandler() {

    companion object {
        val SUBCUTANEOUS_FAT = MeasurementType.devicePercent(
            "subcutaneous_fat", R.string.measurement_type_subcutaneous_fat,
            icon = MeasurementTypeIcon.IC_M_FAT_FOOD, color = 0xFFE57373.toInt()
        )
        val DESIRABLE_WEIGHT = MeasurementType.deviceKg(
            "desirable_weight", R.string.measurement_type_desirable_weight,
            icon = MeasurementTypeIcon.IC_M_GOAL, color = 0xFF8BC34A.toInt()
        )
        val METABOLIC_AGE = MeasurementType.deviceInt(
            "metabolic_age", R.string.measurement_type_metabolic_age,
            icon = MeasurementTypeIcon.IC_M_TIMER, color = 0xFF795548.toInt()
        )
        val BODY_SCORE = MeasurementType.deviceFloat(
            "body_score", R.string.measurement_type_body_score,
            icon = MeasurementTypeIcon.IC_M_ANALYTICS, color = 0xFF26C6DA.toInt()
        )
        val TOTAL_MUSCLE = MeasurementType.devicePercent(
            "total_muscle", R.string.measurement_type_total_muscle,
            icon = MeasurementTypeIcon.IC_M_WORKOUT, color = 0xFF2E7D32.toInt()
        )

        private val HB_BODY_FAT_CAPS = setOf(
            DeviceCapability.LIVE_WEIGHT_STREAM,
            DeviceCapability.BODY_COMPOSITION
        )
        private val HB_BODY_FAT = DeviceSupport(
            id = "hb.body_fat",
            displayName = "HB Body Fat",
            capabilities = HB_BODY_FAT_CAPS,
            implemented = HB_BODY_FAT_CAPS,
            linkMode = LinkMode.CONNECT_GATT,
            measurementTypes = listOf(
                SUBCUTANEOUS_FAT, DESIRABLE_WEIGHT, METABOLIC_AGE, BODY_SCORE, TOTAL_MUSCLE
            )
        )

        private val SERVICE = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        private val CHAR_NOTIFY = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        private val CHAR_WRITE = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")

        private const val START_APP = 0xA5
        private const val START_SCALE = 0x5A
        private const val FRAME_END = 0xAA
        private const val ACTIVE_CONTEXT = 0x26

        private const val OP_WEIGHT = 0x10
        private const val OP_IMPEDANCE = 0x11
        private const val OP_START_A = 0x33
        private const val OP_START_B = 0x44
        private const val OP_START_C = 0x17

        private const val MAX_POLLS_BEFORE_WEIGHT_ONLY = 30
    }

    private data class VendorFrame(
        val context: Int,
        val opcode: Int,
        val payload: ByteArray,
    )

    private var latestWeightKg: Float? = null
    private var latestImpedanceOhm: Int? = null
    private var measurementPublished = false
    private var weightFramesSeen = 0
    private var pollsSent = 0

    override val models = listOf(HB_BODY_FAT)

    override fun supportFor(device: ScannedDeviceInfo): DeviceSupport? {
        if (!device.name.trim().startsWith("HB Body Fat", ignoreCase = true)) return null

        return HB_BODY_FAT
    }

    override fun onConnected(user: ScaleUser) {
        latestWeightKg = null
        latestImpedanceOhm = null
        measurementPublished = false
        weightFramesSeen = 0
        pollsSent = 0

        setNotifyOn(SERVICE, CHAR_NOTIFY)

        // Match the observed companion-app sequence before polling for measurements.
        repeat(2) {
            sendCommand(OP_START_A, byteArrayOf(0x00), withResponse = true)
            sendCommand(OP_START_A, byteArrayOf(0x00), withResponse = true)
            sendCommand(OP_START_B, byteArrayOf(), withResponse = true)
            sendCommand(OP_START_C, byteArrayOf(0x01), withResponse = true)
        }

        queueMeasurementPoll()
        userInfo(R.string.bt_info_step_on_scale)
    }

    override fun onDisconnected() {
        latestWeightKg = null
        latestImpedanceOhm = null
        measurementPublished = false
        weightFramesSeen = 0
        pollsSent = 0
    }

    override fun onNotification(characteristic: UUID, data: ByteArray, user: ScaleUser) {
        if (characteristic != CHAR_NOTIFY || measurementPublished) return

        val frame = parseScaleFrame(data) ?: return

        when (frame.opcode) {
            OP_WEIGHT -> {
                handleWeightFrame(frame.payload)
                maybePublish(user)
                if (!measurementPublished) {
                    if (latestImpedanceOhm == null && weightFramesSeen >= MAX_POLLS_BEFORE_WEIGHT_ONLY) {
                        publishMeasurement(user, weightOnly = true)
                    } else {
                        queueMeasurementPoll()
                    }
                }
            }

            OP_IMPEDANCE -> {
                handleImpedanceFrame(frame.payload)
                maybePublish(user)
            }

            OP_START_A, OP_START_B, OP_START_C -> {
                logD(
                    "HB Body Fat ack opcode=0x${frame.opcode.toString(16).uppercase(Locale.US)} " +
                        "ctx=0x${frame.context.toString(16).uppercase(Locale.US)}"
                )
            }

            else -> {
                logD(
                    "HB Body Fat unhandled opcode=0x${frame.opcode.toString(16).uppercase(Locale.US)} " +
                        "ctx=0x${frame.context.toString(16).uppercase(Locale.US)}"
                )
            }
        }
    }

    private fun handleWeightFrame(payload: ByteArray) {
        if (payload.size < 6) {
            logW("HB Body Fat weight payload too short: ${payload.size}")
            return
        }

        val weightRaw = u16be(payload, payload.size - 2)
        val weightKg = weightRaw / 100.0f
        if (weightKg !in 5.0f..300.0f) {
            logW("HB Body Fat weight out of range: raw=$weightRaw")
            return
        }

        latestWeightKg = weightKg
        weightFramesSeen += 1
        userInfo(R.string.bluetooth_scale_info_measuring_weight, weightKg)
        logD("HB Body Fat weight frame: $weightKg kg")
    }

    private fun handleImpedanceFrame(payload: ByteArray) {
        if (payload.size < 2) {
            logW("HB Body Fat impedance payload too short: ${payload.size}")
            return
        }

        val impedance = u16be(payload, payload.size - 2)
        if (impedance !in SenheBodyCompositionLib.MIN_IMPEDANCE_OHM..SenheBodyCompositionLib.MAX_IMPEDANCE_OHM) {
            logW("HB Body Fat impedance out of range: $impedance")
            return
        }

        latestImpedanceOhm = impedance
        logD("HB Body Fat impedance frame: $impedance ohm")
    }

    private fun maybePublish(user: ScaleUser) {
        if (measurementPublished) return
        if (latestWeightKg == null || latestImpedanceOhm == null) return

        publishMeasurement(user, weightOnly = false)
    }

    private fun publishMeasurement(user: ScaleUser, weightOnly: Boolean) {
        val weight = latestWeightKg ?: return
        val impedance = latestImpedanceOhm

        val measurement = ScaleMeasurement().apply {
            userId = user.id
            dateTime = Date()
            this[MeasurementType.WEIGHT] = Kg(weight)
        }

        if (!weightOnly &&
            impedance != null &&
            impedance in SenheBodyCompositionLib.MIN_IMPEDANCE_OHM..SenheBodyCompositionLib.MAX_IMPEDANCE_OHM
        ) {
            measurement[MeasurementType.IMPEDANCE] = Ohm(impedance.toFloat())

            val lib = SenheBodyCompositionLib(
                gender = user.gender,
                age = user.age,
                activityLevel = user.activityLevel,
                weightKg = weight,
                heightCm = user.bodyHeight,
                impedanceOhm = impedance.toFloat()
            )
            if (lib.isBodyCompositionSupported) {
                measurement[MeasurementType.BODY_FAT] = Percent(lib.fatPercentage)
                measurement[SUBCUTANEOUS_FAT] = Percent(lib.subcutaneousFatPercentage)
                measurement[MeasurementType.WATER] = Percent(lib.waterPercentage)
                measurement[TOTAL_MUSCLE] = Percent(lib.muscleMassPercentage)
                measurement[MeasurementType.MUSCLE] = Percent(lib.skeletalMusclePercentage)
                measurement[MeasurementType.PROTEIN] = Percent(lib.proteinPercentage)
                measurement[MeasurementType.VISCERAL_FAT] = lib.visceralFat
                measurement[MeasurementType.BONE] = Kg(lib.boneMassKg)
                measurement[MeasurementType.LBM] = Kg(lib.fatFreeMassKg)
                measurement[DESIRABLE_WEIGHT] = Kg(lib.desirableWeightKg)
                measurement[METABOLIC_AGE] = lib.bodyAge.toInt()
                measurement[BODY_SCORE] = lib.bodyScore
                measurement[MeasurementType.BMR] = Kcal(lib.basalMetabolicRate)
            }
        }

        measurementPublished = true
        publish(measurement)
        requestDisconnect()
    }

    private fun queueMeasurementPoll() {
        if (measurementPublished) return
        if (pollsSent >= MAX_POLLS_BEFORE_WEIGHT_ONLY && latestImpedanceOhm == null) return

        pollsSent += 1
        sendCommand(OP_WEIGHT, byteArrayOf(0x02), withResponse = false)
    }

    private fun sendCommand(opcode: Int, payload: ByteArray, withResponse: Boolean) {
        val packet = buildCommand(opcode, payload)
        writeTo(SERVICE, CHAR_WRITE, packet, withResponse = withResponse)
    }

    private fun buildCommand(opcode: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 4
        val frame = ByteArray(length + 2)
        frame[0] = START_APP.toByte()
        frame[1] = length.toByte()
        frame[2] = ACTIVE_CONTEXT.toByte()
        frame[3] = opcode.toByte()
        if (payload.isNotEmpty()) {
            payload.copyInto(frame, destinationOffset = 4)
        }
        frame[frame.lastIndex - 1] = xorChecksum(frame, 1, frame.lastIndex - 2)
        frame[frame.lastIndex] = FRAME_END.toByte()
        return frame
    }

    private fun parseScaleFrame(data: ByteArray): VendorFrame? {
        if (data.size < 6) {
            logW("HB Body Fat frame too short: ${data.size}")
            return null
        }
        if ((data[0].toInt() and 0xFF) != START_SCALE || (data.last().toInt() and 0xFF) != FRAME_END) {
            logW("HB Body Fat invalid frame markers")
            return null
        }

        val declaredLength = data[1].toInt() and 0xFF
        if (declaredLength + 2 != data.size) {
            logW("HB Body Fat invalid frame length: declared=$declaredLength actual=${data.size}")
            return null
        }

        val expectedChecksum = data[data.lastIndex - 1]
        val actualChecksum = xorChecksum(data, 1, data.lastIndex - 2)
        if (expectedChecksum != actualChecksum) {
            logW("HB Body Fat checksum mismatch")
            return null
        }

        return VendorFrame(
            context = data[2].toInt() and 0xFF,
            opcode = data[3].toInt() and 0xFF,
            payload = data.copyOfRange(4, data.lastIndex - 1)
        )
    }

    private fun xorChecksum(data: ByteArray, from: Int, toInclusive: Int): Byte {
        var xor = 0
        for (idx in from..toInclusive) {
            xor = xor xor (data[idx].toInt() and 0xFF)
        }
        return xor.toByte()
    }

    private fun u16be(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or
            (data[offset + 1].toInt() and 0xFF)
    }
}
