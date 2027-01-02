package com.upbhulekh.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

data class VoterState(val code: String, val nameEn: String, val nameHi: String)
data class VoterDistrict(val code: String, val nameEn: String, val nameHi: String)
data class VoterAc(val acNumber: Int, val nameEn: String, val nameHi: String)
data class VoterLanguage(val code: String, val label: String)
data class VoterRollType(
    val id: String,
    val displayName: String,
    val rollTypeRefId: String,
    val pdfGenType: String,
    val revisionNo: Int,
    val year: Int,
    val publishDate: String
)
data class VoterPart(val partNumber: Int, val partName: String)
data class VoterCaptcha(val id: String, val imageBytes: ByteArray)
data class VoterPdfResult(val fileName: String, val bytes: ByteArray)

class VoterCaptchaException(message: String) : Exception(message)

/**
 * 100% Native Election Commission of India (ECI) Electoral Roll PDF client.
 *
 * Verified live 2027-01-02 against voters.eci.gov.in backend:
 *  - GET  https://gateway-voters.eci.gov.in/api/v1/common/states/
 *  - GET  https://gateway-voters.eci.gov.in/api/v1/common/districts/{stateCd}
 *  - GET  https://gateway-voters.eci.gov.in/api/v1/common/acs/{districtCd}
 *  - GET  https://gateway-voters.eci.gov.in/api/v1/printing-publish/get-publish-eroll-type
 *         (RSA-OAEP-SHA256 + AES-256-GCM encrypted query params + accept_yek/accept_rotcev headers)
 *  - POST https://gateway-voters.eci.gov.in/api/v1/printing-publish/get-ac-languages
 *  - POST https://gateway-voters.eci.gov.in/api/v1/printing-publish/get-publish-part-list
 *         (RSA-OAEP-SHA256 + AES-256-GCM encrypted JSON body)
 *  - GET  https://gateway-voters.eci.gov.in/api/v1/captcha-service/generateCaptcha/EROLL
 *  - POST https://gateway-voters.eci.gov.in/api/v1/printing-publish/generate-published-pdfs
 *         (encrypted body; returns CDN path when refId=="CDN" or fileId for gateway-vpd.eci.gov.in)
 *
 * Uses pure JDK crypto (`javax.crypto` + `java.security`), zero extra dependencies.
 */
object VoterRollApi {
    const val PORTAL_URL = "https://voters.eci.gov.in/download-eroll"
    private const val API_BASE = "https://gateway-voters.eci.gov.in/api/v1/"
    private const val VPD_BASE = "https://gateway-vpd.eci.gov.in/api/v1/ext-printing-publish/"
    private const val CDN_BASE = "https://voters.eci.gov.in/eroll/"
    private const val MIS_KEY = "EROLLA32DVI09AJH"
    private const val ORIGIN = "https://voters.eci.gov.in"
    private const val REFERER = "https://voters.eci.gov.in/"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private const val ECI_RSA_PUB_KEY_B64 =
        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEArb7++BxL/YN8OIln+6FL9Gnw5DNmQ/VFZXss+J+TuQyJc891JbqbijxYQNEin2c2u+CnpXpoGQ/1gUSzDMJeNS3sNSlIUykp2dt7xIm/cmV4sZ/c769vCxVRosMfRaZJnBAah+m1X26lEhnOo0wpAB9Txr8RIyBe6h7PiQWykeJeh6UacOBBX28kgkq7+vJhW8HgB38lt32XRocznRYwS9LqR7ZweFmQhTr1+EGrqiEKCOCxMYgHR2SQckb96hZ9kWzfzeun4bUO5oXKJciLkiS1IgKieADEvYLgu129ZIpn1H+8H+8ikNNVETqEDDMtqcQcQmWppJvcWHaXAs+f8QIDAQAB"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val rng = SecureRandom()

    private val client = SharedHttp.client(
        connectTimeoutSec = 15,
        readTimeoutSec = 45,
        writeTimeoutSec = 20,
        retryOnConnectionFailure = true
    )

    private val publicKey by lazy {
        val der = b64Decode(ECI_RSA_PUB_KEY_B64)
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
    }

    private fun baseHeaders(builder: Request.Builder): Request.Builder = builder
        .header("User-Agent", UA)
        .header("Origin", ORIGIN)
        .header("Referer", REFERER)
        .header("Accept", "application/json, text/plain, */*")
        .header("applicationName", "VSP")
        .header("PLATFORM-TYPE", "ECIWEB")
        .header("channelidobo", "VSP")
        .header("CurrentRole", "citizen")

    private const val B64_STD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val B64_URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private fun encodeBase64(bytes: ByteArray, alphabet: String, pad: Boolean): String {
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            out.append(alphabet[b0 ushr 2])
            out.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (has1) out.append(alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)]) else if (pad) out.append('=')
            if (has2) out.append(alphabet[b2 and 0x3F]) else if (pad) out.append('=')
            i += 3
        }
        return out.toString()
    }

    internal fun b64Std(bytes: ByteArray): String = encodeBase64(bytes, B64_STD, pad = true)
    internal fun b64Url(bytes: ByteArray): String = encodeBase64(bytes, B64_URL, pad = false)

    internal fun b64Decode(input: String): ByteArray {
        val out = ByteArray((input.length * 3) / 4 + 3)
        var outLen = 0
        var buf = 0
        var bits = 0
        for (ch in input) {
            val v = when (ch) {
                in 'A'..'Z' -> ch.code - 'A'.code
                in 'a'..'z' -> ch.code - 'a'.code + 26
                in '0'..'9' -> ch.code - '0'.code + 52
                '+', '-' -> 62
                '/', '_' -> 63
                '=' -> break
                ' ', '\n', '\r', '\t' -> continue
                else -> throw IllegalArgumentException("Invalid Base64 character")
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outLen++] = ((buf ushr bits) and 0xFF).toByte()
            }
        }
        return out.copyOf(outLen)
    }

    private fun rsaEncryptKey(aesKey: ByteArray): ByteArray {
        val rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        val spec = OAEPParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA256,
            PSource.PSpecified.DEFAULT
        )
        rsa.init(Cipher.ENCRYPT_MODE, publicKey, spec)
        return rsa.doFinal(aesKey)
    }

    private fun aesGcmEncrypt(aesKey: ByteArray, iv: ByteArray, plainUtf8: String): ByteArray {
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        return aes.doFinal(plainUtf8.toByteArray(Charsets.UTF_8))
    }

    /** Wraps a JSON body using ECI's RSA-OAEP(SHA-256) + AES-256-GCM envelope. */
    internal fun encryptEnvelope(jsonPayload: String): JSONObject {
        val aesKey = ByteArray(32).also { rng.nextBytes(it) }
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val ct = aesGcmEncrypt(aesKey, iv, jsonPayload)
        val ek = rsaEncryptKey(aesKey)
        return JSONObject()
            .put("encryptedPayload", b64Std(ct))
            .put("encryptedKey", b64Std(ek))
            .put("iv", b64Std(iv))
    }

    private fun JSONObject.safeStr(key: String): String =
        if (isNull(key)) "" else optString(key, "").let { if (it == "null") "" else it.trim() }

    private fun extractErrorMessage(raw: String, fallback: String): String {
        return runCatching {
            val o = JSONObject(raw)
            o.safeStr("message").ifBlank { o.safeStr("error") }.ifBlank { fallback }
        }.getOrDefault(fallback)
    }

    // ---- Public API Parsing Helpers (unit-testable) ----

    internal fun parseStates(raw: String): List<VoterState> {
        val arr = JSONArray(raw)
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val code = o.safeStr("stateCd")
                if (code.isBlank()) continue
                add(VoterState(code, o.safeStr("stateName"), o.safeStr("stateNameHindi")))
            }
        }.sortedBy { it.nameEn }
    }

    internal fun parseDistricts(raw: String): List<VoterDistrict> {
        val arr = JSONArray(raw)
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val code = o.safeStr("districtCd")
                if (code.isBlank()) continue
                add(VoterDistrict(code, o.safeStr("districtValue"), o.safeStr("districtValueHindi")))
            }
        }.sortedBy { it.nameEn }
    }

    internal fun parseAcs(raw: String): List<VoterAc> {
        val arr = JSONArray(raw)
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val num = o.optInt("asmblyNo", -1)
                if (num <= 0) continue
                add(VoterAc(num, o.safeStr("asmblyName").trim(), o.safeStr("asmblyNameL1").trim()))
            }
        }.sortedBy { it.acNumber }
    }

    internal fun parseRollTypes(raw: String): List<VoterRollType> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("payload") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.safeStr("isActive").equals("N", ignoreCase = true)) continue
                val id = o.safeStr("id")
                val refId = o.safeStr("rollTypeRefId")
                val pdfGen = o.safeStr("pdfGenType")
                if (id.isBlank() || refId.isBlank() || pdfGen.isBlank()) continue
                add(
                    VoterRollType(
                        id = id,
                        displayName = o.safeStr("displayName").ifBlank { id },
                        rollTypeRefId = refId,
                        pdfGenType = pdfGen,
                        revisionNo = o.optInt("revisionNo", 1),
                        year = o.optInt("year", 0),
                        publishDate = o.safeStr("publishDate")
                    )
                )
            }
        }
    }

    internal fun parseLanguages(raw: String): List<VoterLanguage> {
        val root = JSONObject(raw)
        val payload = root.optJSONObject("payload") ?: return emptyList()
        return buildList {
            val keys = payload.keys()
            while (keys.hasNext()) {
                val code = keys.next()
                val label = payload.safeStr(code).ifBlank { code }
                if (code.isNotBlank()) add(VoterLanguage(code, label))
            }
        }
    }

    internal fun parseParts(raw: String): List<VoterPart> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("payload") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val num = o.optInt("partNumber", -1)
                if (num <= 0) continue
                add(VoterPart(num, o.safeStr("partName")))
            }
        }.sortedBy { it.partNumber }
    }

    // ---- Live Network Calls ----

    suspend fun fetchStates(): List<VoterState> = withContext(Dispatchers.IO) {
        val req = baseHeaders(Request.Builder().url("${API_BASE}common/states/")).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("राज्य सूची लोड नहीं हुई (HTTP ${resp.code})")
            parseStates(raw)
        }
    }

    suspend fun fetchDistricts(stateCode: String): List<VoterDistrict> = withContext(Dispatchers.IO) {
        val req = baseHeaders(Request.Builder().url("${API_BASE}common/districts/$stateCode")).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("जिला सूची लोड नहीं हुई (HTTP ${resp.code})")
            parseDistricts(raw)
        }
    }

    suspend fun fetchAcs(districtCode: String): List<VoterAc> = withContext(Dispatchers.IO) {
        val req = baseHeaders(Request.Builder().url("${API_BASE}common/acs/$districtCode")).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("विधानसभा सूची लोड नहीं हुई (HTTP ${resp.code})")
            parseAcs(raw)
        }
    }

    suspend fun fetchRollTypes(stateCode: String, year: Int): List<VoterRollType> = withContext(Dispatchers.IO) {
        val aesKey = ByteArray(32).also { rng.nextBytes(it) }
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val encKey = b64Url(rsaEncryptKey(aesKey))
        val encIv = b64Url(iv)
        val encState = b64Url(aesGcmEncrypt(aesKey, iv, JSONObject.quote(stateCode)))
        val encYear = b64Url(aesGcmEncrypt(aesKey, iv, year.toString()))
        val encMis = b64Url(aesGcmEncrypt(aesKey, iv, JSONObject.quote(MIS_KEY)))
        val url = "${API_BASE}printing-publish/get-publish-eroll-type" +
            "?stateCd=$encState&year=$encYear&misKey=$encMis"
        val req = baseHeaders(Request.Builder().url(url))
            .header("accept_yek", encKey)
            .header("accept_rotcev", encIv)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("रोल प्रकार लोड नहीं हुए (HTTP ${resp.code})")
            parseRollTypes(raw)
        }
    }

    suspend fun fetchLanguages(
        stateCode: String,
        acNumber: Int,
        roll: VoterRollType
    ): List<VoterLanguage> = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("stateCd", stateCode)
            .put("acNumber", acNumber)
            .put("rollTypeRefId", roll.rollTypeRefId)
            .put("pdfGenType", roll.pdfGenType)
        val req = baseHeaders(
            Request.Builder()
                .url("${API_BASE}printing-publish/get-ac-languages")
                .post(body.toString().toRequestBody(JSON_MEDIA))
        ).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("भाषा सूची लोड नहीं हुई (HTTP ${resp.code})")
            parseLanguages(raw)
        }
    }

    suspend fun fetchParts(
        stateCode: String,
        acNumber: Int,
        roll: VoterRollType,
        year: Int
    ): List<VoterPart> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("stateCd", stateCode)
            .put("acNumber", acNumber)
            .put("rollTypeRefId", roll.rollTypeRefId)
            .put("pdfGenType", roll.pdfGenType)
            .put("revisionNo", roll.revisionNo)
            .put("year", year)
            .put("misKey", MIS_KEY)
        val envelope = encryptEnvelope(payload.toString())
        val req = baseHeaders(
            Request.Builder()
                .url("${API_BASE}printing-publish/get-publish-part-list")
                .post(envelope.toString().toRequestBody(JSON_MEDIA))
        ).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException(
                    extractErrorMessage(raw, "मतदान केंद्र सूची लोड नहीं हुई (HTTP ${resp.code})")
                )
            }
            parseParts(raw)
        }
    }

    suspend fun fetchCaptcha(): VoterCaptcha = withContext(Dispatchers.IO) {
        val req = baseHeaders(
            Request.Builder().url("${API_BASE}captcha-service/generateCaptcha/EROLL")
        ).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("कैप्चा लोड नहीं हुआ (HTTP ${resp.code})")
            val obj = JSONObject(raw)
            val id = obj.safeStr("id")
            val b64 = obj.safeStr("captcha").substringAfter("base64,")
            if (id.isBlank() || b64.isBlank()) {
                throw IllegalStateException("कैप्चा डेटा खाली मिला।")
            }
            val bytes = b64Decode(b64)
            if (bytes.size < 16) throw IllegalStateException("कैप्चा इमेज अमान्य है।")
            VoterCaptcha(id = id, imageBytes = bytes)
        }
    }

    /**
     * Submits the encrypted download request (max 10 part numbers per call)
     * and fetches each generated Electoral Roll PDF natively as raw bytes.
     */
    suspend fun downloadRollPdfs(
        stateCode: String,
        districtCode: String,
        acNumber: Int,
        roll: VoterRollType,
        langCode: String,
        partNumbers: List<Int>,
        captchaId: String,
        captchaText: String
    ): List<VoterPdfResult> = withContext(Dispatchers.IO) {
        val parts = partNumbers.distinct().sorted().take(10)
        if (parts.isEmpty()) throw IllegalStateException("कम से कम 1 भाग (Part) चुनें।")
        val cleanCap = captchaText.trim()
        if (cleanCap.isEmpty()) throw IllegalStateException("कृपया कैप्चा कोड दर्ज करें।")

        val partArr = JSONArray().apply { parts.forEach { put(it) } }
        val payload = JSONObject()
            .put("stateCd", stateCode)
            .put("acNumber", acNumber)
            .put("partNumberList", partArr)
            .put("districtCd", districtCode)
            .put("captcha", cleanCap)
            .put("captchaId", captchaId)
            .put("langCd", langCode)
            .put("publishedRollId", roll.id)
            .put("misKey", MIS_KEY)
        val envelope = encryptEnvelope(payload.toString())
        val req = baseHeaders(
            Request.Builder()
                .url("${API_BASE}printing-publish/generate-published-pdfs")
                .post(envelope.toString().toRequestBody(JSON_MEDIA))
        ).build()

        val (refId, fileRefs) = client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val msg = extractErrorMessage(raw, "")
            if (!resp.isSuccessful) {
                if (msg.contains("captcha", ignoreCase = true) || msg.contains("catpcha", ignoreCase = true)) {
                    throw VoterCaptchaException("कैप्चा गलत है। नया कैप्चा डालकर फिर कोशिश करें।")
                }
                throw IllegalStateException(
                    msg.ifBlank { "वोटर लिस्ट PDF नहीं बन सकी (HTTP ${resp.code})।" }
                )
            }
            val obj = JSONObject(raw)
            val statusCode = obj.optInt("statusCode", 200)
            if (statusCode != 200) {
                val errMsg = obj.safeStr("message")
                if (errMsg.contains("captcha", ignoreCase = true) || errMsg.contains("catpcha", ignoreCase = true)) {
                    throw VoterCaptchaException("कैप्चा गलत है। नया कैप्चा डालकर फिर कोशिश करें।")
                }
                throw IllegalStateException(errMsg.ifBlank { "वोटर लिस्ट उपलब्ध नहीं है।" })
            }
            val arr = obj.optJSONArray("payload") ?: JSONArray()
            val refs = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotBlank() && item != "null") add(item)
                }
            }
            if (refs.isEmpty()) {
                val info = obj.safeStr("message")
                throw IllegalStateException(info.ifBlank { "इस भाग की PDF अभी उपलब्ध नहीं है।" })
            }
            obj.safeStr("refId") to refs
        }

        val results = mutableListOf<VoterPdfResult>()
        fileRefs.forEachIndexed { idx, ref ->
            val pdf = if (refId.equals("CDN", ignoreCase = true)) {
                downloadFromCdn(ref, stateCode, acNumber, parts.getOrNull(idx) ?: (idx + 1))
            } else {
                downloadByFileId(ref, stateCode, acNumber, parts.getOrNull(idx) ?: (idx + 1))
            }
            results.add(pdf)
        }
        results
    }

    private fun downloadFromCdn(path: String, stateCode: String, acNumber: Int, fallbackPart: Int): VoterPdfResult {
        val cleanPath = path.trimStart('/')
        val url = if (cleanPath.startsWith("http://") || cleanPath.startsWith("https://")) {
            cleanPath
        } else {
            "$CDN_BASE$cleanPath"
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("PDF डाउनलोड नहीं हुई (HTTP ${resp.code})")
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            if (bytes.size < 4 || bytes[0] != '%'.code.toByte() || bytes[1] != 'P'.code.toByte()) {
                throw IllegalStateException("डाउनलोड की गई फ़ाइल वैध PDF नहीं है।")
            }
            val rawName = url.substringAfterLast('/').substringBefore('?')
                .replace(Regex("""[\\/:*?"<>|]+"""), "_")
                .trim()
                .ifBlank { "VoterList-${stateCode}-AC${acNumber}-Part${fallbackPart}.pdf" }
            val safeName = if (rawName.endsWith(".pdf", ignoreCase = true)) rawName else "$rawName.pdf"
            VoterPdfResult(safeName, bytes)
        }
    }

    private fun downloadByFileId(fileId: String, stateCode: String, acNumber: Int, fallbackPart: Int): VoterPdfResult {
        val url = "${VPD_BASE}get-published-file?fileId=${java.net.URLEncoder.encode(fileId, "UTF-8")}"
        val req = baseHeaders(Request.Builder().url(url)).build()
        return client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("PDF डाउनलोड नहीं हुई (HTTP ${resp.code})")
            val obj = JSONObject(raw)
            val b64 = obj.safeStr("payload").substringAfter("base64,")
            if (b64.isBlank()) throw IllegalStateException("PDF डेटा खाली मिला।")
            val bytes = b64Decode(b64)
            if (bytes.size < 4 || bytes[0] != '%'.code.toByte() || bytes[1] != 'P'.code.toByte()) {
                throw IllegalStateException("प्राप्त डेटा वैध PDF नहीं है।")
            }
            val refName = obj.safeStr("refId")
                .replace(Regex("""[\\/:*?"<>|]+"""), "_")
                .trim()
                .ifBlank { "VoterList-${stateCode}-AC${acNumber}-Part${fallbackPart}.pdf" }
            val safeName = if (refName.endsWith(".pdf", ignoreCase = true)) refName else "$refName.pdf"
            VoterPdfResult(safeName, bytes)
        }
    }
}
