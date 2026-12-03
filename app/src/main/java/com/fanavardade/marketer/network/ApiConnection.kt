package com.fanavardade.marketer.network

import android.content.Context
import android.util.Log
import okhttp3.*
import java.io.IOException
import com.fanavardade.marketer.R

object ApiConnection {
    // متد عمومی برای ارسال داده‌ها به سرور
    fun sendData(
        context: Context,
        endpoint: String,
        data: Map<String, String?>,
        authorizationToken: String? = null, // اضافه کردن پارامتر برای توکن
        callback: (Boolean, String?) -> Unit
    ) {
        val client = OkHttpClient()

        // دریافت URL پایه از strings.xml
        val serverUrl: String = context.getString(R.string.api_base_url)
        val jsonBody = FormBody.Builder()

        // اضافه کردن پارامترها به درخواست
        for ((key, value) in data) {
            jsonBody.add(key, value ?: "")
        }

        // لاگ‌گیری داده‌هایی که به سرور ارسال می‌شوند
        val requestBodyString = formBodyToString(jsonBody.build())
        Log.d("ApiConnection", "داده‌های ارسالی به سرور: $requestBodyString")

        // ساخت URL نهایی
        val finalUrl = "$serverUrl$endpoint"

        // ساخت درخواست
        val requestBuilder = Request.Builder()
            .url(finalUrl)  // استفاده از URL پایه + اندپوینت
            .post(jsonBody.build())

        // اضافه کردن هدر Authorization فقط در صورتی که authorizationToken وجود داشته باشد
        authorizationToken?.let {
            requestBuilder.addHeader("Authorization", "Bearer $it")
        }

        val request = requestBuilder.build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("ApiConnection", "خطا در ارسال درخواست: ${e.message}")
                callback(false, e.message)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    // استفاده از peekBody() برای دریافت محتویات پاسخ
                    val responseData = response.peekBody(Long.MAX_VALUE).string()
                    Log.d("ApiConnection", "پاسخ سرور: $responseData")
                    callback(response.isSuccessful, responseData)
                } catch (e: Exception) {
                    Log.e("ApiConnection", "خطا در دریافت داده‌های پاسخ: ${e.message}")
                    callback(false, e.message)
                }
            }
        })
    }

    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /**
     * POST فرم با کد HTTP در callback (۰ = خطای شبکه) — برای سرویس موقعیت، که باید ۴۰۱
     * (توکن منقضی) و پاسخ JSON سرور («onduty») را از هم تشخیص دهد.
     */
    fun post(
        context: Context,
        endpoint: String,
        data: Map<String, String?>,
        authorizationToken: String?,
        callback: (Int, String?) -> Unit
    ) {
        val body = FormBody.Builder().apply { for ((k, v) in data) add(k, v ?: "") }.build()
        val builder = Request.Builder()
            .url(context.getString(R.string.api_base_url) + endpoint)
            .addHeader("Accept", "application/json")
            .post(body)
        authorizationToken?.let { builder.addHeader("Authorization", "Bearer $it") }

        sharedClient.newCall(builder.build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("ApiConnection", "$endpoint شکست خورد: ${e.message}")
                callback(0, e.message)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val text = try { it.body?.string() } catch (e: Exception) { null }
                    Log.d("ApiConnection", "$endpoint → ${it.code}")
                    callback(it.code, text)
                }
            }
        })
    }

    private fun formBodyToString(formBody: FormBody): String {
        val bodyStringBuilder = StringBuilder()
        for (i in 0 until formBody.size) {
            bodyStringBuilder.append(formBody.name(i)).append("=").append(formBody.value(i))
            if (i < formBody.size - 1) {
                bodyStringBuilder.append("&")
            }
        }
        return bodyStringBuilder.toString()
    }
}
