package com.wordway.android.platform

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialCustomException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AndroidGoogleAuthAdapterTest {
    private val validWebClientId = "123456789012-wordwayprodweb987654.apps.googleusercontent.com"

    @Test
    fun `passes exact lowercase hex SHA-256 of rawNonce and returns rawNonce with idToken`(): Unit =
        runBlocking {
            var capturedClientId: String? = null
            var capturedHashedNonce: String? = null
            val adapter =
                AndroidGoogleAuthAdapter(
                    webClientId = "  $validWebClientId  ",
                    credentialFetcher =
                        GoogleCredentialFetcher { clientId, hashedNonce ->
                            capturedClientId = clientId
                            capturedHashedNonce = hashedNonce
                            "  eyJhbGciOiJSUzI1NiJ9.payload.sig  "
                        },
                    rawNonceGenerator = { "wordway-nonce-vector-2026" },
                )

            val result = adapter.signIn()

            val success = assertIs<AndroidGoogleSignInResult.Success>(result)
            assertEquals("eyJhbGciOiJSUzI1NiJ9.payload.sig", success.idToken)
            assertEquals("wordway-nonce-vector-2026", success.rawNonce)
            assertEquals(validWebClientId, capturedClientId)
            // Independent SHA-256("wordway-nonce-vector-2026") hex vector matching server security.ts
            assertEquals(
                "b442207c5bfc8729cfa024b7998426c4b7ae479a3c046a7e9311795200ef119d",
                capturedHashedNonce,
            )
        }

    @Test
    fun `default SecureRandom rawNonce generator produces unique URL-safe nonces with 64-char hex hashes`(): Unit =
        runBlocking {
            val capturedHashes = mutableListOf<String>()
            val adapter =
                AndroidGoogleAuthAdapter(
                    webClientId = validWebClientId,
                    credentialFetcher =
                        GoogleCredentialFetcher { _, hashedNonce ->
                            capturedHashes.add(hashedNonce)
                            "google-jwt-token"
                        },
                )

            val first = assertIs<AndroidGoogleSignInResult.Success>(adapter.signIn())
            val second = assertIs<AndroidGoogleSignInResult.Success>(adapter.signIn())

            assertNotEquals(first.rawNonce, second.rawNonce)
            assertTrue(first.rawNonce.length >= 32)
            assertTrue(first.rawNonce.all { it.isLetterOrDigit() || it == '-' || it == '_' })
            assertEquals(2, capturedHashes.size)
            assertNotEquals(capturedHashes[0], capturedHashes[1])
            capturedHashes.forEach { hex ->
                assertEquals(64, hex.length)
                assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
            }
            assertEquals(AndroidGoogleAuthAdapter.sha256Hex(first.rawNonce), capturedHashes[0])
            assertEquals(AndroidGoogleAuthAdapter.sha256Hex(second.rawNonce), capturedHashes[1])
        }

    @Test
    fun `rejects blank, dev, and placeholder webClientId fail-closed without invoking CredentialManager`(): Unit =
        runBlocking {
            val invalidIds =
                listOf(
                    "",
                    "   ",
                    "replace-with-web-client-id.apps.googleusercontent.com",
                    "dev-client.apps.googleusercontent.com",
                    "placeholder.apps.googleusercontent.com",
                    "not-google-client-id",
                )
            invalidIds.forEach { badId ->
                var fetcherCalled = false
                val adapter =
                    AndroidGoogleAuthAdapter(
                        webClientId = badId,
                        credentialFetcher =
                            GoogleCredentialFetcher { _, _ ->
                                fetcherCalled = true
                                "should-never-be-called"
                            },
                    )
                val result = adapter.signIn()
                val unavailable = assertIs<AndroidGoogleSignInResult.Unavailable>(result)
                assertTrue(unavailable.messageVi.isNotBlank())
                assertTrue(!fetcherCalled, "CredentialFetcher must not be called for invalid client ID: '$badId'")
            }
        }

    @Test
    fun `maps user cancellation, unavailable providers, malformed credentials, and blank tokens cleanly`(): Unit =
        runBlocking {
            val cancelledAdapter =
                AndroidGoogleAuthAdapter(
                    webClientId = validWebClientId,
                    credentialFetcher =
                        GoogleCredentialFetcher { _, _ ->
                            throw GetCredentialCancellationException("User dismissed sheet")
                        },
                )
            assertIs<AndroidGoogleSignInResult.Cancelled>(cancelledAdapter.signIn())

            val unavailableExceptions =
                listOf(
                    NoCredentialException("No Google account"),
                    GetCredentialProviderConfigurationException("Play Services missing"),
                    GetCredentialUnsupportedException("Unsupported device"),
                )
            unavailableExceptions.forEach { ex ->
                val adapter =
                    AndroidGoogleAuthAdapter(
                        webClientId = validWebClientId,
                        credentialFetcher = GoogleCredentialFetcher { _, _ -> throw ex },
                    )
                val outcome = assertIs<AndroidGoogleSignInResult.Unavailable>(adapter.signIn())
                assertTrue(outcome.messageVi.isNotBlank())
            }

            val failedExceptions =
                listOf(
                    GoogleIdTokenParsingException(IllegalArgumentException("Malformed bundle")),
                    GetCredentialInterruptedException("Interrupted"),
                    IllegalStateException("Unexpected error"),
                )
            failedExceptions.forEach { ex ->
                val adapter =
                    AndroidGoogleAuthAdapter(
                        webClientId = validWebClientId,
                        credentialFetcher = GoogleCredentialFetcher { _, _ -> throw ex },
                    )
                val outcome = assertIs<AndroidGoogleSignInResult.Failed>(adapter.signIn())
                assertTrue(outcome.messageVi.isNotBlank())
            }

            val blankTokenAdapter =
                AndroidGoogleAuthAdapter(
                    webClientId = validWebClientId,
                    credentialFetcher = GoogleCredentialFetcher { _, _ -> "   " },
                )
            assertIs<AndroidGoogleSignInResult.Failed>(blankTokenAdapter.signIn())
        }

    @Test
    fun `rethrows coroutine CancellationException without swallowing it`(): Unit =
        runBlocking {
            val adapter =
                AndroidGoogleAuthAdapter(
                    webClientId = validWebClientId,
                    credentialFetcher =
                        GoogleCredentialFetcher { _, _ ->
                            throw CancellationException("Scope cancelled")
                        },
                )
            assertFailsWith<CancellationException> {
                adapter.signIn()
            }
        }

    @Test
    fun `classifies OAuth console SHA-1 and network GetCredentialException messages cleanly`(): Unit =
        runBlocking {
            val configErrors =
                listOf(
                    GetCredentialUnknownException("[28444] Developer console is not set up correctly."),
                    GetCredentialCustomException("com.google.android.gms.common.api.ApiException", "10: Reauth failed"),
                )
            configErrors.forEach { err ->
                val adapter =
                    AndroidGoogleAuthAdapter(
                        webClientId = validWebClientId,
                        credentialFetcher = GoogleCredentialFetcher { _, _ -> throw err },
                    )
                val failed = assertIs<AndroidGoogleSignInResult.Failed>(adapter.signIn())
                assertTrue(
                    failed.messageVi.contains("SHA-1"),
                    "Expected SHA-1 guidance in: ${failed.messageVi}",
                )
            }

            val networkAdapter =
                AndroidGoogleAuthAdapter(
                    webClientId = validWebClientId,
                    credentialFetcher =
                        GoogleCredentialFetcher { _, _ ->
                            throw GetCredentialUnknownException("7: A network error occurred")
                        },
                )
            val networkFailed = assertIs<AndroidGoogleSignInResult.Failed>(networkAdapter.signIn())
            assertTrue(
                networkFailed.messageVi.contains("kết nối mạng"),
                "Expected network guidance in: ${networkFailed.messageVi}",
            )
        }

    @Test
    fun `fetchCredentialWithFallback retries and keeps OAuth console error`(): Unit =
        runBlocking {
            var fallbackCalls = 0
            val recovered =
                fetchCredentialWithFallback(
                    primaryFetch = { throw GetCredentialUnknownException("oem provider quirk") },
                    fallbackFetch = {
                        fallbackCalls += 1
                        "recovered-response"
                    },
                )
            assertEquals(1, fallbackCalls)
            assertEquals("recovered-response", recovered)

            var fallbackAfterCancel = false
            assertFailsWith<GetCredentialCancellationException> {
                fetchCredentialWithFallback(
                    primaryFetch = { throw GetCredentialCancellationException("User cancelled") },
                    fallbackFetch = {
                        fallbackAfterCancel = true
                        "should-not-run"
                    },
                )
            }
            assertTrue(!fallbackAfterCancel)

            val preservedError =
                assertFailsWith<GetCredentialUnknownException> {
                    fetchCredentialWithFallback(
                        primaryFetch = {
                            throw GetCredentialUnknownException("[28444] Developer console is not set up correctly")
                        },
                        fallbackFetch = { throw NoCredentialException("No credentials found") },
                    )
                }
            assertTrue(preservedError.message.orEmpty().contains("28444"))
        }
}
