package com.observability.sfdc.service

import com.observability.sfdc.dto.SalesforceQueryResult
import com.observability.sfdc.service.base.SalesforceServiceInterface
import com.observability.sfdc.service.impl.SalesforceAuthService
import org.slf4j.LoggerFactory
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.web.client.RestTemplate
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI

abstract class SalesforceBaseService(
    protected val authService: SalesforceAuthService,
    protected val apiVersion: String
) : SalesforceServiceInterface {
    protected val logger = LoggerFactory.getLogger(this::class.java)
    protected val restTemplate = RestTemplate()

    internal open fun <T> executeWithToken(
        operationName: String,
        fallback: T,
        action: (token: String, instanceUrl: String) -> T
    ): T {
        val tokenResponse = authService.getAccessToken() ?: return fallback
        return try {
            action(tokenResponse.accessToken!!, tokenResponse.instanceUrl!!)
        } catch (e: Exception) {
            logger.error("Error $operationName: ${e.message}")
            fallback
        }
    }

    protected fun createHeaders(token: String, contentType: MediaType? = null): HttpHeaders {
        return HttpHeaders().apply {
            setBearerAuth(token)
            contentType?.let { this.contentType = it }
        }
    }

    protected fun buildUri(instanceUrl: String, path: String, useTooling: Boolean = true): UriComponentsBuilder {
        val apiPath = if (useTooling) "tooling" else ""
        val baseUrl = if (apiPath.isNotEmpty()) "$instanceUrl/services/data/$apiVersion/$apiPath/$path"
                      else "$instanceUrl/services/data/$apiVersion/$path"
        return UriComponentsBuilder.fromUriString(baseUrl)
    }

    protected fun <T> querySalesforceStrict(
        operationName: String,
        query: String,
        typeReference: ParameterizedTypeReference<SalesforceQueryResult<T>>,
        useTooling: Boolean = true
    ): List<T> {
        val tokenResponse = authService.getAccessToken()
            ?: throw IllegalStateException("No Salesforce access token available for $operationName")
        val accessToken = tokenResponse.accessToken
            ?: throw IllegalStateException("Salesforce access token missing for $operationName")
        val instanceUrl = tokenResponse.instanceUrl
            ?: throw IllegalStateException("Salesforce instance URL missing for $operationName")

        val uri = buildUri(instanceUrl, "query", useTooling)
            .queryParam("q", query)
            .build()
            .toUri()
        val entity = HttpEntity<Unit>(createHeaders(accessToken))
        val response = restTemplate.exchange(uri, HttpMethod.GET, entity, typeReference)
        return response.body?.records ?: emptyList()
    }

    protected fun <T> streamSalesforcePages(
        operationName: String,
        query: String,
        typeReference: ParameterizedTypeReference<SalesforceQueryResult<T>>,
        expectedOrgId: String? = null,
        useTooling: Boolean = true,
        batchSize: Int = 200,
        shouldContinue: () -> Boolean = { true },
        onPage: (List<T>) -> Unit
    ): Int {
        val tokenResponse = authService.getAccessToken()
            ?: throw IllegalStateException("No Salesforce access token available for $operationName")
        val accessToken = tokenResponse.accessToken
            ?: throw IllegalStateException("Salesforce access token missing for $operationName")
        val instanceUrl = tokenResponse.instanceUrl
            ?: throw IllegalStateException("Salesforce instance URL missing for $operationName")
        if (expectedOrgId != null && tokenResponse.orgId != expectedOrgId) {
            throw IllegalStateException(
                "Salesforce token org mismatch for $operationName: expected $expectedOrgId, got ${tokenResponse.orgId}"
            )
        }

        val headers = createHeaders(accessToken).apply {
            if (batchSize > 0) set("Sforce-Query-Options", "batchSize=$batchSize")
        }
        var uri: URI = buildUri(instanceUrl, "query", useTooling)
            .queryParam("q", query)
            .build()
            .toUri()
        var pages = 0

        while (shouldContinue()) {
            val body = restTemplate.exchange(
                uri,
                HttpMethod.GET,
                HttpEntity<Unit>(headers),
                typeReference
            ).body ?: break
            pages++
            if (body.records.isNotEmpty()) {
                onPage(body.records)
            }
            if (body.done) break
            val next = body.nextRecordsUrl ?: break
            uri = URI.create(if (next.startsWith("http://") || next.startsWith("https://")) next else instanceUrl + next)
        }
        return pages
    }

    override fun <T> querySalesforce(
        operationName: String,
        query: String,
        typeReference: ParameterizedTypeReference<SalesforceQueryResult<T>>,
        useTooling: Boolean
    ): List<T> {
        return executeWithToken(operationName, emptyList()) { token, instanceUrl ->
            val uri = buildUri(instanceUrl, "query", useTooling)
                .queryParam("q", query)
                .build()
                .toUri()

            val entity = HttpEntity<Unit>(createHeaders(token))
            val response = restTemplate.exchange(uri, HttpMethod.GET, entity, typeReference)
            val result = response.body
            val records = result?.records ?: emptyList()
            
            if (records.isEmpty()) {
                logger.info("$operationName: Query returned 0 records. Total size in Salesforce: ${result?.totalSize ?: "unknown"}")
            }
            
            records
        }
    }
}
