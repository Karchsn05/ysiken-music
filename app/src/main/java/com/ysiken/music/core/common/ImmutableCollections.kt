package com.ysiken.music.core.common

import androidx.compose.runtime.Immutable

/**
 * Lightweight Compose-stable collection wrappers.
 * Jetpack Compose treats standard Kotlin List/Set as unstable (causing recompositions).
 * By wrapping them in @Immutable interfaces without external Gradle dependencies,
 * Compose compiler can reliably perform smart recomposition skipping.
 */
@Immutable
interface ImmutableList<out T> : List<T>

@Immutable
interface ImmutableSet<out T> : Set<T>

@Immutable
private class ImmutableListImpl<out T>(
    private val delegate: List<T>
) : ImmutableList<T>, List<T> by delegate {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is List<*>) return false
        return delegate == other
    }

    override fun hashCode(): Int = delegate.hashCode()

    override fun toString(): String = delegate.toString()
}

@Immutable
private class ImmutableSetImpl<out T>(
    private val delegate: Set<T>
) : ImmutableSet<T>, Set<T> by delegate {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Set<*>) return false
        return delegate == other
    }

    override fun hashCode(): Int = delegate.hashCode()

    override fun toString(): String = delegate.toString()
}

fun <T> List<T>.toImmutableList(): ImmutableList<T> {
    return if (this is ImmutableList<T>) this else ImmutableListImpl(this.toList())
}

fun <T> Set<T>.toImmutableSet(): ImmutableSet<T> {
    return if (this is ImmutableSet<T>) this else ImmutableSetImpl(this.toSet())
}

fun <T> emptyImmutableList(): ImmutableList<T> = emptyList<T>().toImmutableList()

fun <T> emptyImmutableSet(): ImmutableSet<T> = emptySet<T>().toImmutableSet()

fun <T> immutableListOf(vararg elements: T): ImmutableList<T> = elements.toList().toImmutableList()

fun <T> immutableSetOf(vararg elements: T): ImmutableSet<T> = elements.toSet().toImmutableSet()
