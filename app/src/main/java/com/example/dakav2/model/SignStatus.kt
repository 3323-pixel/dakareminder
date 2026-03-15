package com.example.dakav2.model

import kotlinx.serialization.Serializable

@Serializable
data class SignStatus(
    val data: SignData,
    val code: Int,
    val msg: String? = null
)

@Serializable
data class SignData(
    val allCount: Int,
    val signCount: Int,
    val derateCount: Int,
    val index0OutTime: Boolean,
    val index0Submit: Boolean,
    val index0OutCity: Boolean,
    val index1OutTime: Boolean,
    val index1Submit: Boolean,
    val index1OutCity: Boolean,
    val index2OutTime: Boolean,
    val index2Submit: Boolean,
    val index2OutCity: Boolean
)
