package com.signagex.ai.domain.model.common

import com.google.gson.GsonBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Compositions as the CMS saves them must parse (the API client's own Gson setup). */
class CompositionParseTest {
    private val gson = GsonBuilder().setLenient().create()

    @Test
    fun `decimal font size, stroke, blur and rotation parse`() {
        // One decimal used to fail the whole content response.
        val json = """{"id":"o1","type":"text","x":"0","y":"0","width":"100","height":"40",
            "properties":{"text":"Hi","fontSize":39.91275,"strokeWidth":1.5,"shadowBlur":20.5,"rotation":12.3}}"""
        val obj = gson.fromJson(json, CompositionObject::class.java)
        assertEquals("Hi", obj.properties?.text)
        assertEquals(39.91275, obj.properties?.fontSize!!, 0.0)
    }

    @Test
    fun `a data feed binding parses, with a numeric row mode too`() {
        val json = """{"id":"o2","type":"text","x":"0","y":"0","width":"100","height":"40",
            "properties":{"text":"qwwee","dataFeed":{"feedId":"f1","feedName":"manual","columnId":"c1",
            "rowMode":"all","initialRow":5,"step":1,"cycleDuration":5,"enableCycleReset":false,
            "matchColumnId":"","matchValue":""}}}"""
        val binding = gson.fromJson(json, CompositionObject::class.java).properties?.dataFeed!!
        assertEquals("f1", binding.feedId)
        assertEquals("c1", binding.columnId)
        assertEquals("all", binding.rowMode)
        assertEquals(5.0, binding.initialRow!!, 0.0)
        assertEquals(false, binding.enableCycleReset)

        val fixed = gson.fromJson(json.replace("\"rowMode\":\"all\"", "\"rowMode\":3"), CompositionObject::class.java)
        assertEquals("3", fixed.properties?.dataFeed?.rowMode)
    }

    @Test
    fun `an element without a binding has none`() {
        val json = """{"id":"o3","type":"content","x":"0","y":"0","width":"1","height":"1","properties":{"download_url":"a.png"}}"""
        assertNull(gson.fromJson(json, CompositionObject::class.java).properties?.dataFeed)
    }
}
