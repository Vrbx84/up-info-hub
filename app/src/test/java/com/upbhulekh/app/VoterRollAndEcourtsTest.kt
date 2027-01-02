package com.upbhulekh.app

import com.upbhulekh.app.data.EcourtsApi
import com.upbhulekh.app.data.VoterRollApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoterRollAndEcourtsTest {

    @Test
    fun extractsEcourtsComponentsJsPath() {
        val html = """
            <html><head>
            <script src="/ecourtindia_v6/js/jquery.min.js"></script>
            <script type="text/javascript" src="/ecourtindia_v6/js/components.js?v=1798781407"></script>
            </head></html>
        """.trimIndent()
        assertEquals("/ecourtindia_v6/js/components.js?v=1798781407", EcourtsApi.extractComponentsJsPath(html))
        assertNull(EcourtsApi.extractComponentsJsPath("<html><body>no scripts</body></html>"))
    }

    @Test
    fun extractsRotatedEcourtsDelimeterHeader() {
        val jsLive = """
            var delimeter="ljfghui45";
            headers: {
                "delimeter": delimeter,
                "Fvcnvvvg46":delimeter
            }
        """.trimIndent()
        assertEquals("Fvcnvvvg46" to "ljfghui45", EcourtsApi.extractDelimeterHeader(jsLive))

        val jsConst = """
            const delimeter = 'abc999';
            {'delimeter': delimeter, 'X9kLm2': delimeter}
        """.trimIndent()
        assertEquals("X9kLm2" to "abc999", EcourtsApi.extractDelimeterHeader(jsConst))

        assertNull(EcourtsApi.extractDelimeterHeader("var foo = 'bar';"))
    }

    @Test
    fun base64RoundTripsStdAndUrlSafe() {
        val samples = listOf(
            byteArrayOf(),
            byteArrayOf(0x00),
            byteArrayOf(0xFB.toByte(), 0xFF.toByte()),
            byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xFE.toByte()),
            "hello world ?><+/=".toByteArray(Charsets.UTF_8)
        )
        for (bytes in samples) {
            val std = VoterRollApi.b64Std(bytes)
            val url = VoterRollApi.b64Url(bytes)
            assertTrue(!url.contains('=') && !url.contains('+') && !url.contains('/'))
            assertArrayEquals(bytes, VoterRollApi.b64Decode(std))
            assertArrayEquals(bytes, VoterRollApi.b64Decode(url))
            assertArrayEquals(bytes, VoterRollApi.b64Decode(" $std\n"))
        }
    }

    @Test
    fun encryptEnvelopeProducesValidEciStructure() {
        val payload = """{"stateCd":"S24","acNumber":1,"year":2027}"""
        val env = VoterRollApi.encryptEnvelope(payload)
        val encPayload = env.getString("encryptedPayload")
        val encKey = env.getString("encryptedKey")
        val iv = env.getString("iv")

        assertEquals(12, VoterRollApi.b64Decode(iv).size)
        assertEquals(256, VoterRollApi.b64Decode(encKey).size)
        // AES-GCM ciphertext = plaintext bytes + 16-byte auth tag
        assertEquals(payload.toByteArray(Charsets.UTF_8).size + 16, VoterRollApi.b64Decode(encPayload).size)
        assertTrue(encPayload.isNotBlank())
    }

    @Test
    fun parsesVoterRollStatesDistrictsAcs() {
        val statesJson = """
            [
              {"stateCd":"S24","stateName":"Uttar Pradesh","stateNameHindi":"उत्तर प्रदेश"},
              {"stateCd":"S04","stateName":"Bihar","stateNameHindi":"बिहार"},
              {"stateCd":"","stateName":"Invalid"}
            ]
        """.trimIndent()
        val states = VoterRollApi.parseStates(statesJson)
        assertEquals(2, states.size)
        assertEquals("S04", states[0].code)
        assertEquals("S24", states[1].code)
        assertEquals("उत्तर प्रदेश", states[1].nameHi)

        val distJson = """
            [
              {"districtCd":"S2442","districtValue":"Pratapgarh","districtValueHindi":"प्रतापगढ"},
              {"districtCd":"S2401","districtValue":"Saharanpur","districtValueHindi":"सहारनपुर"}
            ]
        """.trimIndent()
        val dists = VoterRollApi.parseDistricts(distJson)
        assertEquals(2, dists.size)
        assertEquals("Pratapgarh", dists[0].nameEn)

        val acJson = """
            [
              {"asmblyNo":3,"asmblyName":"Saharanpur Nagar","asmblyNameL1":"सहारनपुर नगर"},
              {"asmblyNo":1,"asmblyName":"Behat","asmblyNameL1":"बेहट"}
            ]
        """.trimIndent()
        val acs = VoterRollApi.parseAcs(acJson)
        assertEquals(2, acs.size)
        assertEquals(1, acs[0].acNumber)
        assertEquals("बेहट", acs[0].nameHi)
    }

    @Test
    fun parsesVoterRollTypesLanguagesAndParts() {
        val rollsJson = """
            {
              "payload": [
                {"id":"r1","displayName":"SSR DraftRoll - 2027","rollTypeRefId":"SSR-DraftRoll","pdfGenType":"MR","revisionNo":1,"year":2027,"publishDate":"2027-01-01","isActive":"Y"},
                {"id":"r2","displayName":"Old Inactive","rollTypeRefId":"OLD","pdfGenType":"MR","revisionNo":1,"year":2027,"isActive":"N"}
              ]
            }
        """.trimIndent()
        val rolls = VoterRollApi.parseRollTypes(rollsJson)
        assertEquals(1, rolls.size)
        assertEquals("r1", rolls[0].id)
        assertEquals("SSR-DraftRoll", rolls[0].rollTypeRefId)

        val langsJson = """{"payload":{"HIN":"HINDI","ENG":"ENGLISH"}}"""
        val langs = VoterRollApi.parseLanguages(langsJson)
        assertEquals(2, langs.size)
        assertTrue(langs.any { it.code == "HIN" && it.label == "HINDI" })

        val partsJson = """
            {
              "payload": [
                {"partNumber":12,"partName":"Primary School B"},
                {"partNumber":2,"partName":"Primary School A"},
                {"partNumber":0,"partName":"Skip"}
              ]
            }
        """.trimIndent()
        val parts = VoterRollApi.parseParts(partsJson)
        assertEquals(2, parts.size)
        assertEquals(2, parts[0].partNumber)
        assertEquals(12, parts[1].partNumber)
    }
}
