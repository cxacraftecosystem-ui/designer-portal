package com.designprototype.workshop.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.designprototype.workshop.ArtisanAadhaarField
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MaskedFieldsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shows(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    private fun obfuscated(hidden: Boolean) = SemanticsMatcher.expectValue(SemanticsProperties.IsPasswordObfuscated, hidden)

    private fun typeKeys(keys: String) {
        val field = compose.onNode(hasSetTextAction())
        keys.forEach { key ->
            field.performTextInput(key.toString())
            compose.waitForIdle()
        }
    }

    @Test
    fun typingADateShowsItsSlashesAndCommitsTheDay() {
        var date by mutableStateOf<LocalDate?>(null)
        compose.setContent {
            DesignWorkshopTheme(darkTheme = false) {
                FieldDateField(label = "Date of birth", value = date, onValueChange = { date = it })
            }
        }
        typeKeys("1508")
        compose.onNode(hasSetTextAction()).assert(shows("15/08"))
        assertEquals(null, date)
        typeKeys("1990")
        compose.onNode(hasSetTextAction()).assert(shows("15/08/1990"))
        assertEquals(LocalDate.of(1990, 8, 15), date)
    }

    @Test
    fun typingAnAadhaarNumberGroupsItInFoursAndKeepsOnlyTwelveDigits() {
        var aadhaar by mutableStateOf("")
        compose.setContent {
            DesignWorkshopTheme(darkTheme = false) {
                ArtisanAadhaarField(
                    value = aadhaar, error = null, warning = null, required = true,
                    focusRequester = remember { FocusRequester() }, onValueChange = { aadhaar = it }
                )
            }
        }
        typeKeys("1234a5")
        compose.onNode(hasSetTextAction()).assert(shows("1234 5"))
        typeKeys("678-901234")
        assertEquals("123456789012", aadhaar)
        compose.onNode(hasSetTextAction()).assert(shows("1234 5678 9012"))
    }

    @Test
    fun thePasswordStaysHiddenUntilTheToggleShowsIt() {
        var password by mutableStateOf("")
        compose.setContent {
            DesignWorkshopTheme(darkTheme = false) {
                var revealed by remember { mutableStateOf(false) }
                PasswordField(
                    value = password, onValueChange = { password = it }, revealed = revealed,
                    label = { Text("Password") },
                    trailingIcon = { PasswordRevealIcon(revealed = revealed, onToggle = { revealed = !revealed }) }
                )
            }
        }
        val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.IsPasswordObfuscated))
        field.performTextInput("s3cret!")
        compose.waitForIdle()
        assertEquals("s3cret!", password)
        field.assert(obfuscated(true))
        compose.onNodeWithContentDescription("Show password").performClick()
        field.assert(obfuscated(false))
        field.assert(shows("s3cret!"))
        compose.onNodeWithContentDescription("Hide password").performClick()
        field.assert(obfuscated(true))
        assertEquals("s3cret!", password)
    }

    @Test
    fun typingTheOtpKeepsDigitsAndCompletesOnce() {
        var code by mutableStateOf("")
        val completed = mutableListOf<String>()
        compose.setContent {
            DesignWorkshopTheme(darkTheme = false) {
                OtpCodeField(value = code, onValueChange = { code = it }, label = "6-digit code", onComplete = { completed += it })
            }
        }
        typeKeys("12a3456")
        assertEquals("123456", code)
        assertEquals(listOf("123456"), completed)
    }
}
