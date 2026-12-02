package com.redraft.ui.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ViewerTopBarTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val longTitle = "A very long research paper title that must ellipsize.pdf"

    @Test
    fun edit_mode_keeps_the_title_counter_and_all_actions_separate() {
        composeRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.width(360.dp)) {
                    ViewerTopBar(
                        title = longTitle,
                        pageIndex = 0,
                        pageCount = 6,
                        zoom = 2f,
                        editMode = true,
                        hasSelection = true,
                        canEditSelection = true,
                        onBack = {},
                        onFitWidth = {},
                        onOpenOverview = {},
                        onToggleEditMode = {},
                        onEditText = {},
                        onNothingSelected = {},
                        onCannotEdit = {},
                        canUndo = true,
                        canRedo = true,
                    )
                }
            }
        }

        // Primary actions visible in Edit mode
        composeRule.onNodeWithContentDescription("Back").assertIsDisplayed()
        composeRule.onNodeWithText("1 / 6").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Undo").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Redo").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Edit selected text").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Edit mode").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("More options").assertIsDisplayed()

        // Fit width and Page overview are in the overflow menu, not as direct icons
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.onNodeWithText("Fit width").assertIsDisplayed()
        composeRule.onNodeWithText("Page overview").assertIsDisplayed()

        // Dismiss menu
        composeRule.onNodeWithText("Fit width").performClick()

        // Bounds: back does not overlap the counter, title or Edit-text action;
        // title does not overlap the counter; title width > 0.
        val back = composeRule.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot
        val counter = composeRule.onNodeWithText("1 / 6").fetchSemanticsNode().boundsInRoot
        val editText = composeRule
            .onNodeWithContentDescription("Edit selected text")
            .fetchSemanticsNode().boundsInRoot
        val title = composeRule.onNodeWithText(longTitle, substring = true)
            .fetchSemanticsNode().boundsInRoot

        assertFalse("the back arrow must not overlap the page counter", back.overlaps(counter))
        assertFalse("the Edit-text action must not overlap the back arrow", back.overlaps(editText))
        assertFalse("the title must not overlap the back arrow", title.overlaps(back))
        assertTrue("the title must keep a real width", title.width > 0f)
        assertFalse("the title must not overlap the page counter", title.overlaps(counter))
    }

    @Test
    fun read_mode_keeps_primary_actions_visible() {
        composeRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.width(360.dp)) {
                    ViewerTopBar(
                        title = longTitle,
                        pageIndex = 0,
                        pageCount = 6,
                        zoom = 2f,
                        editMode = false,
                        hasSelection = false,
                        canEditSelection = false,
                        onBack = {},
                        onFitWidth = {},
                        onOpenOverview = {},
                        onToggleEditMode = {},
                        onEditText = {},
                        onNothingSelected = {},
                        onCannotEdit = {},
                    )
                }
            }
        }

        // Read mode: fit width, page overview, pencil visible; no More options
        composeRule.onNodeWithContentDescription("Back").assertIsDisplayed()
        composeRule.onNodeWithText("1 / 6").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Fit width").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Page overview").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Edit mode").assertIsDisplayed()

        // More options should not exist in Read mode
        composeRule.onNodeWithContentDescription("More options").assertDoesNotExist()

        // No Undo/Redo/Edit text in Read mode
        composeRule.onNodeWithContentDescription("Undo").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Redo").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Edit selected text").assertDoesNotExist()
    }
}