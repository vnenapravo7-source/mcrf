package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class ResourceMonitorTemperatureTest {
    @Test fun unitsAndMissingSensorsAreNotConfused() {
        assertEquals(30.6, ResourceMonitorTemperatureValues.battery(306)!!, 0.001)
        assertEquals(84.9, ResourceMonitorTemperatureValues.cpu("84900\n")!!, 0.001)
        assertNull(ResourceMonitorTemperatureValues.battery(null))
        for (raw in listOf(null, "", "NaN", "Infinity", "-274000", "200000"))
            assertNull(ResourceMonitorTemperatureValues.cpu(raw))
        assertTrue(ResourceMonitorTemperatureValues.cpuSensor("cpuss-0"))
        assertTrue(ResourceMonitorTemperatureValues.cpuSensor("cpu-1-2-0"))
        for (type in listOf("battery", "skin", "gpu", "aoss-0", ""))
            assertFalse(ResourceMonitorTemperatureValues.cpuSensor(type))
        assertNull(ResourceMonitorTemperatureValues.status(-1))
        assertNull(ResourceMonitorTemperatureValues.status(7))
    }

    @Test fun freshUnavailableReadingClearsOldTemperatureAndSuspendClearsSnapshot() {
        val model = ResourceMonitorModel()
        val temperature = ResourceMonitorTemperature(30.6, 84.9, 0)
        assertEquals(temperature, model.accept(ResourceMonitorReading(1000, temperature=temperature)).temperature)
        assertEquals(ResourceMonitorTemperature(), model.accept(ResourceMonitorReading(2000)).temperature)
        model.accept(ResourceMonitorReading(3000, temperature=temperature))
        model.suspendSampling()
        assertEquals(ResourceMonitorTemperature(), model.snapshot.temperature)
    }

    @Test fun batteryIsNeverLabelledAsCpuAndDeviceTemperatureHasItsOwnSection() {
        val battery = ResourceMonitorSnapshot(temperature=ResourceMonitorTemperature(batteryCelsius=30.6, thermalStatus=0))
        assertTrue(ResourceMonitorText.hud(battery).lines().last().startsWith("Бат. "))
        val cpu = battery.copy(temperature=battery.temperature.copy(cpuCelsius=84.9))
        assertTrue(ResourceMonitorText.hud(cpu).lines().last().startsWith("CPU "))
        val rows = ResourceMonitorPresentation.sections(battery, true).first().rows.associateBy {it.id}
        assertEquals("—", rows.getValue("temperature-cpu").value)
        assertEquals("Без ограничений", rows.getValue("thermal-status").value)
    }
}
