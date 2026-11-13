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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.health.openscale.core.bluetooth.scales

import com.google.common.truth.Truth.assertThat
import com.health.openscale.core.bluetooth.ScaleCatalog.hex
import com.health.openscale.core.bluetooth.ScaleCatalog.uuid16
import com.health.openscale.core.bluetooth.data.ScaleMeasurement
import com.health.openscale.core.bluetooth.data.ScaleUser
import com.health.openscale.core.data.ActivityLevel
import com.health.openscale.core.data.GenderType
import com.health.openscale.core.data.MeasurementType
import kotlinx.coroutines.CoroutineScope
import org.junit.Test
import java.util.Calendar
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

class HBBodyFatHandlerTest {
    private val notifyCharacteristic = uuid16(0xFFF1)

    // Synthetic packets carrying the inputs from SenheBodyCompositionLibTest:
    // 73.4 kg (0x1CAC) and 554 ohms (0x022A).
    private val weight = hex("5a 0a 26 10 02 00 00 1c 1c ac 92 aa")
    private val impedance = hex("5a 0b 26 11 00 00 00 00 00 02 2a 14 aa")

    @Test
    fun `publishes Senhe values through current measurement types`() {
        val callbacks = CapturingCallbacks()
        val handler = attachedHandler(callbacks)

        handler.handleNotification(notifyCharacteristic, weight)
        assertThat(callbacks.published).isEmpty()
        handler.handleNotification(notifyCharacteristic, impedance)

        val measurement = callbacks.published.single()
        assertThat(measurement.userId).isEqualTo(7)
        assertThat(measurement[MeasurementType.WEIGHT]!!.value).isWithin(0.001f).of(73.4f)
        assertThat(measurement[MeasurementType.IMPEDANCE]!!.value).isEqualTo(554f)
        assertThat(measurement[MeasurementType.BMR]!!.value).isEqualTo(1532f)
        assertThat(measurement[MeasurementType.VISCERAL_FAT]).isEqualTo(9f)
        assertThat(measurement[MeasurementType.PROTEIN]!!.value).isWithin(0.001f).of(21.244638f)

        // Keep the existing app's skeletal-muscle field distinct from total muscle.
        assertThat(measurement[MeasurementType.MUSCLE]!!.value).isWithin(0.001f).of(44.089844f)
        assertThat(measurement[KeepS3Handler.TOTAL_MUSCLE]!!.value).isWithin(0.001f).of(74.10058f)
        assertThat(measurement[OmronWlcHandler.METABOLIC_AGE]).isEqualTo(34)
        assertThat(measurement[HBBodyFatHandler.SUBCUTANEOUS_FAT]!!.value).isWithin(0.001f).of(14.619211f)
        assertThat(measurement[HBBodyFatHandler.DESIRABLE_WEIGHT]!!.value).isWithin(0.001f).of(67.2f)
        assertThat(measurement[HBBodyFatHandler.BODY_SCORE]).isEqualTo(85f)
        assertThat(measurement.values).hasSize(15)

        handler.handleNotification(notifyCharacteristic, impedance)
        assertThat(callbacks.published).hasSize(1)
    }

    @Test
    fun `weight only fallback has no body composition values`() {
        val callbacks = CapturingCallbacks()
        val handler = attachedHandler(callbacks)

        repeat(29) { handler.handleNotification(notifyCharacteristic, weight) }
        assertThat(callbacks.published).isEmpty()
        handler.handleNotification(notifyCharacteristic, weight)

        val measurement = callbacks.published.single()
        assertThat(measurement.values.keys).containsExactly(MeasurementType.WEIGHT)
        assertThat(measurement[MeasurementType.WEIGHT]!!.value).isWithin(0.001f).of(73.4f)
    }

    @Test
    fun `unsupported profiles retain weight and impedance without composition`() {
        val callbacks = CapturingCallbacks()
        val handler = attachedHandler(callbacks, heightCm = 230f)

        handler.handleNotification(notifyCharacteristic, weight)
        handler.handleNotification(notifyCharacteristic, impedance)

        assertThat(callbacks.published.single().values.keys)
            .containsExactly(MeasurementType.WEIGHT, MeasurementType.IMPEDANCE)
    }

    private fun attachedHandler(callbacks: CapturingCallbacks, heightCm: Float = 176f): HBBodyFatHandler {
        val user = ScaleUser(
            id = 7,
            birthday = Calendar.getInstance().apply {
                add(Calendar.YEAR, -36)
                set(Calendar.MONTH, Calendar.JANUARY)
                set(Calendar.DAY_OF_MONTH, 1)
            }.time,
            bodyHeight = heightCm,
            gender = GenderType.MALE,
            activityLevel = ActivityLevel.MODERATE,
        )
        return HBBodyFatHandler().apply {
            attach(
                NoopTransport(), callbacks, NoopSettings(), FixedDataProvider(user),
                CoroutineScope(EmptyCoroutineContext),
            )
            handleConnected(user)
        }
    }

    private class CapturingCallbacks : ScaleDeviceHandler.Callbacks {
        val published = mutableListOf<ScaleMeasurement>()
        override fun onPublish(measurement: ScaleMeasurement) { published += measurement.snapshot() }
        override fun onError(resId: Int, t: Throwable?, vararg args: Any) {
            throw AssertionError("Handler error: $resId", t)
        }
        override fun resolveString(resId: Int, vararg args: Any) = "res:$resId"
    }

    private class NoopTransport : ScaleDeviceHandler.Transport {
        override fun setNotifyOn(service: UUID, characteristic: UUID) = Unit
        override fun write(service: UUID, characteristic: UUID, payload: ByteArray, withResponse: Boolean) = Unit
        override fun read(service: UUID, characteristic: UUID) = Unit
        override fun disconnect() = Unit
        override fun hasCharacteristic(service: UUID, characteristic: UUID) = true
    }

    private class NoopSettings : ScaleDeviceHandler.DriverSettings {
        override fun getInt(key: String, default: Int) = default
        override fun putInt(key: String, value: Int) = Unit
        override fun getString(key: String, default: String?) = default
        override fun putString(key: String, value: String) = Unit
        override fun remove(key: String) = Unit
    }

    private class FixedDataProvider(private val user: ScaleUser) : ScaleDeviceHandler.DataProvider {
        override fun currentUser() = user
        override fun usersForDevice() = listOf(user)
        override fun lastMeasurementFor(userId: Int): ScaleMeasurement? = null
    }
}
