package com.github.tor1ant.govnach

import com.github.tor1ant.govnach.client.Client
import com.github.tor1ant.govnach.client.solveEmojiCaptchaSequence
import com.github.tor1ant.govnach.client.debugSequence
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.openapitools.client.apis.DefaultApi
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.test.Test

/** Временный дебаг: скачивает живущую капчу и печатает, что находит локальный решатель. */
class EmojiCaptchaDebugTest {

    private fun client(): Client = Client(
        DefaultApi(
            httpClientConfig = { config ->
                config.install(ContentNegotiation) {
                    json(Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    })
                }
            }
        )
    )

    @Test
    fun debugSolverOnLiveCaptcha() {
        if (System.getenv("GOVNACH_CAPTCHA_TEST") != "1") return

        runBlocking {
            val client = client()
            val captcha = client.requestEmojiCaptcha(boardId = "b")
            println("id=${captcha.id.take(24)}… image=${captcha.imageBase64?.length} keyboard=${captcha.keyboardBase64.size}")

            captcha.imageBase64?.let { b64 ->
                File("build/captcha-debug/image.png").apply { parentFile.mkdirs() }
                    .writeBytes(Base64.decode(b64))
            }
            captcha.keyboardBase64.forEachIndexed { i, b64 ->
                File("build/captcha-debug/key-$i.png").apply { parentFile.mkdirs() }
                    .writeBytes(Base64.decode(b64))
            }

            println("debug: ${debugSequence(captcha.imageBase64, captcha.keyboardBase64)}")
            val seq = solveEmojiCaptchaSequence(captcha.imageBase64, captcha.keyboardBase64)
            println("solver picks: $seq")
        }
    }
}
