package com.scan3d.structura

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class HeadScanMetadataTest {
    @Test fun validateLocalIdentityWithoutGeometryPriors() {
        val value=JSONObject(HeadScanMetadata.validate(mapOf("name" to " کودک آزمایشی ","dateOfBirth" to "2020-02-29","measuredCircumferenceCm" to 48.0)))
        assertEquals("کودک آزمایشی",value.getString("name"))
        assertEquals("2020-02-29",value.getString("dateOfBirth"))
        assertEquals(48.0,value.getDouble("measuredCircumferenceCm"),.001)
        assertFalse(value.has("targetPoints"));assertFalse(value.has("referenceUpperCm"))
        for(bad in listOf(null,mapOf("name" to "x","dateOfBirth" to "2099-01-01"),mapOf("name" to "x","dateOfBirth" to "2025-02-31"))) {
            var rejected=false;try {HeadScanMetadata.validate(bad)}catch(e:Exception){rejected=true};assertTrue(rejected)
        }
    }
}
