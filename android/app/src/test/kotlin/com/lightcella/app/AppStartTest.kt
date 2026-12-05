package com.lightcella.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppStartTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun aPhoneNotConnectedStartsOnConnect() {
        rule.onNodeWithText("Enter a code").assertExists().performClick()
        rule.onNodeWithText("Continue").assertExists()
    }
}
