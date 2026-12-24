package com.observability.sfdc.service.impl

import com.observability.sfdc.dto.SalesforceTokenResponse
import com.observability.sfdc.service.AuthService
import com.observability.sfdc.service.impl.OrgContextService
import com.observability.sfdc.util.SalesforceAuthStatus
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.annotation.Cacheable
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestTemplate
import java.security.MessageDigest

@Service
class SalesforceAuthService(
    private val orgContextService: OrgContextService,
    private val authStatus: SalesforceAuthStatus,
    @Value($$"${salesforce.login-url}") private val loginUrl: String,
    @Value($$"${salesforce.client-id}") private val clientId: String,
    @Value($$"${salesforce.client-secret}") private val clientSecret: String,
    @Value($$"${salesforce.grant-type}") private val grantType: String
) : AuthService {
    private val restTemplate = RestTemplate()
    private val logger = LoggerFactory.getLogger(SalesforceAuthService::class.java)
    private val credentialFingerprint: String = run {
        val raw = "$loginUrl|$clientId|$clientSecret|$grantType"
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
    }

    fun tokenCacheKey(): String = "credentials:$credentialFingerprint:token"

    @Cacheable(
        value = ["sf_tokens"],
        key = "@salesforceAuthService.tokenCacheKey()",
        unless = "#result == null"
    )
    override fun getAccessToken(): SalesforceTokenResponse? {
        val url = "$loginUrl/services/oauth2/token"
        
        logger.info("Attempting Salesforce authentication at: $url")
        logger.info("Using Grant Type: $grantType")
        
        if (clientId.isBlank()) {
            logger.error("SALESFORCE_CLIENT_ID is blank or missing!")
        } else {
            logger.info("Client ID successfully loaded")
        }

        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_FORM_URLENCODED

        val map = LinkedMultiValueMap<String, String>()
        map.add("grant_type", grantType)
        map.add("client_id", clientId)
        map.add("client_secret", clientSecret)

        val request = HttpEntity(map, headers)

        return try {
            val response = restTemplate.postForObject(url, request, SalesforceTokenResponse::class.java)
            if (response?.accessToken == null || response.instanceUrl == null) {
                logger.error("Salesforce response missing essential fields: $response")
                return null
            }
            logger.info("Successfully authenticated with Salesforce.")
            orgContextService.ensureActiveOrg(response)
            authStatus.markSuccess()
            response
        } catch (e: Exception) {
            logger.error("Error authenticating with Salesforce: ${e.message}")
            authStatus.markError(e.message ?: "Unknown error")
            if (e is HttpClientErrorException) {
                logger.error("Response Body: ${e.responseBodyAsString}")
            }
            null
        }
    }
}
