package com.xlinetv.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-OkHttp, zero-WebView native login flow via X's onboarding/task.json API.
 * Supports username/email + password + alternate identifier challenge + 2FA/email code challenge.
 */
class XAuthClient(
    private val prefs: PrefsStore,
    private val httpClient: ProxyHttpClient
) {

    sealed class LoginResult {
        data class Success(val authToken: String, val ct0: String) : LoginResult()
        data class NeedChallenge(
            val flowToken: String,
            val subtaskId: String,
            val prompt: String
        ) : LoginResult()
        data class Failure(val reason: String) : LoginResult()
    }

    private class MemoryCookieJar : CookieJar {
        private val store = LinkedHashMap<String, Cookie>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.forEach { c ->
                if (c.value.isNotBlank() && c.value != "\"\"") {
                    store[c.name] = c
                }
            }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> = store.values.toList()

        @Synchronized
        fun get(name: String): String? = store[name]?.value
    }

    private var activeJar: MemoryCookieJar? = null
    private var activeGuestToken: String = ""
    private var activeClient: OkHttpClient? = null
    private var pendingPassword: String = ""

    suspend fun login(identifier: String, password: String): LoginResult = withContext(Dispatchers.IO) {
        val cleanId = identifier.trim()
        if (cleanId.isBlank() || password.isBlank()) {
            return@withContext LoginResult.Failure("请输入账号与密码")
        }

        val jar = MemoryCookieJar()
        val client = httpClient.client().newBuilder().cookieJar(jar).build()
        activeJar = jar
        activeClient = client
        pendingPassword = password

        try {
            val guestToken = activateGuestToken(client)
                ?: return@withContext LoginResult.Failure("无法连接 X 获取登录令牌，请检查代理")
            activeGuestToken = guestToken

            // Step 1: Start login flow
            val initPayload = JSONObject().apply {
                put("input_flow_data", JSONObject().apply {
                    put("flow_context", JSONObject().apply {
                        put("debug_overrides", JSONObject())
                        put("start_location", JSONObject().put("location", "splash_screen"))
                    })
                })
                put("subtask_versions", SUBTASK_VERSIONS)
            }
            var resp = postTask(client, guestToken, jar, initPayload, flowName = "login")
                ?: return@withContext LoginResult.Failure("启动登录流程失败")

            var flowToken = resp.optString("flow_token")
            var subtask = firstSubtaskId(resp)

            // Step 2: JS instrumentation subtask (if present)
            if (subtask == "LoginJsInstrumentationSubtask") {
                resp = submitSubtask(
                    client, guestToken, jar, flowToken,
                    JSONObject().apply {
                        put("subtask_id", "LoginJsInstrumentationSubtask")
                        put("js_instrumentation", JSONObject().apply {
                            put("response", "{}")
                            put("link", "next_link")
                        })
                    }
                ) ?: return@withContext LoginResult.Failure("登录初始化失败")
                flowToken = resp.optString("flow_token")
                subtask = firstSubtaskId(resp)
            }

            // Step 3: Submit username/email
            if (subtask == "LoginEnterUserIdentifierSSO" || subtask == "LoginEnterUserIdentifier") {
                resp = submitSubtask(
                    client, guestToken, jar, flowToken,
                    JSONObject().apply {
                        put("subtask_id", subtask)
                        put("settings_list", JSONObject().apply {
                            put("setting_responses", JSONArray().put(
                                JSONObject().apply {
                                    put("key", "user_identifier")
                                    put("response_data", JSONObject().put(
                                        "text_data", JSONObject().put("result", cleanId)
                                    ))
                                }
                            ))
                            put("link", "next_link")
                        })
                    }
                ) ?: return@withContext LoginResult.Failure("提交账号失败")
            }

            advanceAfterResponse(client, guestToken, jar, resp)
        } catch (e: Exception) {
            LoginResult.Failure(e.message ?: "登录异常")
        }
    }

    suspend fun submitChallenge(flowToken: String, subtaskId: String, answer: String): LoginResult =
        withContext(Dispatchers.IO) {
            val client = activeClient ?: return@withContext LoginResult.Failure("登录会话已过期，请重试")
            val jar = activeJar ?: return@withContext LoginResult.Failure("登录会话已过期，请重试")
            val guestToken = activeGuestToken
            val clean = answer.trim()
            if (clean.isBlank()) return@withContext LoginResult.Failure("请输入验证内容")

            try {
                val input = JSONObject().apply {
                    put("subtask_id", subtaskId)
                    put("enter_text", JSONObject().apply {
                        put("text", clean)
                        put("link", "next_link")
                    })
                }
                val resp = submitSubtask(client, guestToken, jar, flowToken, input)
                    ?: return@withContext LoginResult.Failure("验证提交失败")
                advanceAfterResponse(client, guestToken, jar, resp)
            } catch (e: Exception) {
                LoginResult.Failure(e.message ?: "验证异常")
            }
        }

    private fun advanceAfterResponse(
        client: OkHttpClient,
        guestToken: String,
        jar: MemoryCookieJar,
        initialResp: JSONObject
    ): LoginResult {
        var resp = initialResp
        repeat(6) {
            // Check if auth cookies already arrived
            val authToken = jar.get("auth_token")
            val ct0 = jar.get("ct0")
            if (!authToken.isNullOrBlank() && !ct0.isNullOrBlank()) {
                prefs.authToken = authToken
                prefs.ct0 = ct0
                return LoginResult.Success(authToken, ct0)
            }

            val errors = resp.optJSONArray("errors")
            if (errors != null && errors.length() > 0) {
                val msg = errors.optJSONObject(0)?.optString("message").orEmpty()
                return LoginResult.Failure(msg.ifBlank { "账号或密码错误" })
            }

            val flowToken = resp.optString("flow_token")
            val subtaskId = firstSubtaskId(resp)
            when (subtaskId) {
                "LoginEnterPassword" -> {
                    val next = submitSubtask(
                        client, guestToken, jar, flowToken,
                        JSONObject().apply {
                            put("subtask_id", "LoginEnterPassword")
                            put("enter_password", JSONObject().apply {
                                put("password", pendingPassword)
                                put("link", "next_link")
                            })
                        }
                    ) ?: return LoginResult.Failure("提交密码失败")
                    resp = next
                }

                "AccountDuplicationCheck" -> {
                    val next = submitSubtask(
                        client, guestToken, jar, flowToken,
                        JSONObject().apply {
                            put("subtask_id", "AccountDuplicationCheck")
                            put("check_logged_in_account", JSONObject().put("link", "AccountDuplicationCheck_false"))
                        }
                    ) ?: return LoginResult.Failure("登录校验失败")
                    resp = next
                }

                "LoginEnterAlternateIdentifierSubtask" -> {
                    val hint = extractSubtaskPrompt(resp).ifBlank { "请输入绑定的用户名或邮箱确认身份" }
                    return LoginResult.NeedChallenge(flowToken, subtaskId, hint)
                }

                "LoginTwoFactorAuthChallenge", "LoginAcid", "LoginEnterVerificationCode" -> {
                    val hint = extractSubtaskPrompt(resp).ifBlank { "请输入验证码（2FA 或邮箱验证码）" }
                    return LoginResult.NeedChallenge(flowToken, subtaskId, hint)
                }

                "LoginSuccessSubtask", "SuccessExit" -> {
                    val next = submitSubtask(client, guestToken, jar, flowToken, null)
                    if (next != null) resp = next
                    val finalAuth = jar.get("auth_token")
                    val finalCt0 = jar.get("ct0")
                    return if (!finalAuth.isNullOrBlank() && !finalCt0.isNullOrBlank()) {
                        prefs.authToken = finalAuth
                        prefs.ct0 = finalCt0
                        LoginResult.Success(finalAuth, finalCt0)
                    } else {
                        LoginResult.Failure("登录未返回 Cookie，请改用 Cookie 导入")
                    }
                }

                "ArkoseLogin", "LoginArkoseChallenge" -> {
                    return LoginResult.Failure("触发图形风控验证，请用手机扫码页面底部的 Cookie 导入")
                }

                else -> {
                    return LoginResult.Failure("遇到未支持验证步骤 ($subtaskId)，请改用 Cookie 导入")
                }
            }
        }
        return LoginResult.Failure("登录步骤过多，请重试或改用 Cookie 导入")
    }

    private fun activateGuestToken(client: OkHttpClient): String? {
        val req = Request.Builder()
            .url("https://api.x.com/1.1/guest/activate.json")
            .header("Authorization", "Bearer $WEB_BEARER")
            .header("User-Agent", XApiClient.DESKTOP_UA)
            .post("".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            return JSONObject(body).optString("guest_token").takeIf { it.isNotBlank() }
        }
    }

    private fun submitSubtask(
        client: OkHttpClient,
        guestToken: String,
        jar: MemoryCookieJar,
        flowToken: String,
        subtaskInput: JSONObject?
    ): JSONObject? {
        val payload = JSONObject().apply {
            put("flow_token", flowToken)
            val inputs = JSONArray()
            if (subtaskInput != null) inputs.put(subtaskInput)
            put("subtask_inputs", inputs)
        }
        return postTask(client, guestToken, jar, payload, flowName = null)
    }

    private fun postTask(
        client: OkHttpClient,
        guestToken: String,
        jar: MemoryCookieJar,
        payload: JSONObject,
        flowName: String?
    ): JSONObject? {
        val url = if (flowName != null) {
            "https://api.x.com/1.1/onboarding/task.json?flow_name=$flowName"
        } else {
            "https://api.x.com/1.1/onboarding/task.json"
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $WEB_BEARER")
            .header("x-guest-token", guestToken)
            .header("x-twitter-active-user", "yes")
            .header("x-twitter-client-language", "zh-cn")
            .header("User-Agent", XApiClient.DESKTOP_UA)
            .header("Origin", "https://x.com")
            .header("Referer", "https://x.com/")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        jar.get("ct0")?.let { reqBuilder.header("x-csrf-token", it) }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            return try {
                JSONObject(text)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun firstSubtaskId(resp: JSONObject): String {
        val arr = resp.optJSONArray("subtasks") ?: return ""
        return if (arr.length() > 0) arr.optJSONObject(0)?.optString("subtask_id").orEmpty() else ""
    }

    private fun extractSubtaskPrompt(resp: JSONObject): String {
        val first = resp.optJSONArray("subtasks")?.optJSONObject(0) ?: return ""
        val enterText = first.optJSONObject("enter_text") ?: return ""
        val primary = enterText.optJSONObject("header")
            ?.optJSONObject("primary_text")?.optString("text").orEmpty()
        val secondary = enterText.optJSONObject("header")
            ?.optJSONObject("secondary_text")?.optString("text").orEmpty()
        return listOf(primary, secondary).filter { it.isNotBlank() }.joinToString(" · ")
    }

    companion object {
        private const val WEB_BEARER =
            "AAAAAAAAAAAAAAAAAAAAANRILgAAAAAAnNwIzUejRCOuH5E6I8xnZz4puTs%3D1Zv7ttfk8LF81IUq16cHjhLTvJu4FA33AGWWjCpTnA"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val SUBTASK_VERSIONS = JSONObject().apply {
            put("action_list", 2)
            put("alert_dialog", 1)
            put("app_download_cta", 1)
            put("check_logged_in_account", 1)
            put("choice_selection", 3)
            put("contacts_live_sync_permission_prompt", 0)
            put("cta", 7)
            put("email_verification", 2)
            put("end_flow", 1)
            put("enter_date", 1)
            put("enter_email", 2)
            put("enter_password", 5)
            put("enter_phone", 2)
            put("enter_recaptcha", 1)
            put("enter_text", 5)
            put("enter_username", 2)
            put("generic_urt", 3)
            put("in_app_notification", 1)
            put("interest_picker", 3)
            put("js_instrumentation", 1)
            put("menu_dialog", 1)
            put("notifications_permission_prompt", 2)
            put("open_account", 2)
            put("open_home_timeline", 1)
            put("open_link", 1)
            put("phone_verification", 4)
            put("privacy_options", 1)
            put("security_key", 3)
            put("select_avatar", 4)
            put("select_banner", 2)
            put("settings_list", 7)
            put("show_code", 1)
            put("sign_up", 2)
            put("sign_up_review", 4)
            put("tweet_selection_urt", 1)
            put("update_users", 1)
            put("upload_media", 1)
            put("user_recommendations_list", 4)
            put("user_recommendations_urt", 1)
            put("wait_spinner", 3)
            put("web_modal", 1)
        }
    }
}
