/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// ArchiveParser.kt and ByteBufferSource.kt, Revived d47ea5ba. Bounded, non-mutating JNI ABI.
package com.hycnyl.ehbinder.site

import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.decodeFromByteArray

object NativeParser {
    init {
        val local = System.getProperty("ehbinder.parser")
        if (local == null) System.loadLibrary("ehbinder") else System.load(local)
    }
    private external fun parse(kind: Int, body: ByteArray): ByteArray?
    private inline fun <reified T> read(kind: Int, body: String): T =
        Cbor.decodeFromByteArray(parse(kind, body.toByteArray()) ?: error("Unrecognized page"))
    fun archives(body: String): List<ArchiveOption> = read<List<ArchiveOption>>(0, body)
        .filter { it.res.matches(Regex("[a-zA-Z0-9_-]{1,32}")) }.distinctBy { it.id }
    fun reply(body: String): Reply = read(1, body)
    fun limits(body: String): Limits = read(2, body)
    fun profileUrl(body: String): String = read(3, body)
    fun profile(body: String): Profile = read(4, body)
}
