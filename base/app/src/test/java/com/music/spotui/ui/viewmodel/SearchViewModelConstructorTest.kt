package com.music.spotui.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchViewModelConstructorTest {
    /** What the default factory looks up by reflection; without it, it builds one that saves nothing. */
    @Test fun theFactoryFindsTheSavedStateConstructor() {
        assertTrue(SearchViewModel::class.java.constructors.any { it.parameterTypes.toList() == listOf(SavedStateHandle::class.java) })
    }
}
