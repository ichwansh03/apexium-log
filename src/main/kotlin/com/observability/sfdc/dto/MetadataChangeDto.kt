package com.observability.sfdc.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty

@JsonIgnoreProperties(ignoreUnknown = true)
data class MetadataChangeDto(
    @JsonProperty("Id")
    val id: String,

    @JsonProperty("Name")
    val name: String? = null,

    @JsonProperty("ApiVersion")
    val apiVersion: Double? = null,

    @JsonProperty("Status")
    val status: String? = null,

    @JsonProperty("LengthWithoutComments")
    val lengthWithoutComments: Int? = null,

    @JsonProperty("TableEnumOrId")
    val tableEnumOrId: String? = null,

    @JsonProperty("UsageBeforeInsert")
    val usageBeforeInsert: Boolean? = null,

    @JsonProperty("UsageBeforeUpdate")
    val usageBeforeUpdate: Boolean? = null,

    @JsonProperty("UsageBeforeDelete")
    val usageBeforeDelete: Boolean? = null,

    @JsonProperty("UsageAfterInsert")
    val usageAfterInsert: Boolean? = null,

    @JsonProperty("UsageAfterUpdate")
    val usageAfterUpdate: Boolean? = null,

    @JsonProperty("UsageAfterDelete")
    val usageAfterDelete: Boolean? = null,

    @JsonProperty("UsageAfterUndelete")
    val usageAfterUndelete: Boolean? = null,

    @JsonProperty("LastModifiedDate")
    val lastModifiedDate: String? = null,

    @JsonProperty("SystemModstamp")
    val systemModstamp: String? = null,

    @JsonProperty("LastModifiedBy")
    val lastModifiedBy: UserSummaryDto? = null,

    @JsonProperty("CreatedDate")
    val createdDate: String? = null,

    @JsonProperty("CreatedBy")
    val createdBy: UserSummaryDto? = null,

    @JsonProperty("Body")
    val body: String? = null,

    @JsonProperty("Markup")
    val markup: String? = null
) {
    fun content(): String? = body ?: markup
}
