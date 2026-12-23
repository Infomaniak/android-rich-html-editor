/*
 * Infomaniak Rich HTML Editor - Android
 * Copyright (C) 2024 Infomaniak Network SA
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
package com.infomaniak.lib.richhtmleditor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.AbsSavedState
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.ColorInt
import androidx.annotation.IntRange
import androidx.core.os.bundleOf
import androidx.core.view.updateLayoutParams
import com.infomaniak.lib.richhtmleditor.JsBridge.Companion.FONT_MAX_SIZE
import com.infomaniak.lib.richhtmleditor.JsBridge.Companion.FONT_MIN_SIZE
import com.infomaniak.lib.richhtmleditor.executor.HtmlSetter
import com.infomaniak.lib.richhtmleditor.executor.JsExecutableMethod
import com.infomaniak.lib.richhtmleditor.executor.JsExecutor
import com.infomaniak.lib.richhtmleditor.executor.KeyboardOpener
import com.infomaniak.lib.richhtmleditor.executor.ScriptCssInjector
import com.infomaniak.lib.richhtmleditor.executor.ScriptCssInjector.CodeInjection
import com.infomaniak.lib.richhtmleditor.executor.ScriptCssInjector.CodeInjection.InjectionType
import com.infomaniak.lib.richhtmleditor.executor.SpellCheckHtmlSetter
import com.infomaniak.lib.richhtmleditor.executor.StateSubscriber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.invoke
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * A custom WebView designed to provide simple formatting and editing capabilities to an existing HTML content.
 *
 * The [RichHtmlEditorWebView] class utilizes the `contenteditable` attribute in HTML along with a combination of `execCommand`
 * and custom logic to enable editing and basic formatting of existing HTML.
 *
 * When the [RichHtmlEditorWebView] is instantiated it loads its HTML template and activates the necessary JavaScript mechanisms
 * for the editor to update different format statuses and function properly.
 *
 * To interact with the editor, you can either listen to format status notifications or call methods to modify the current format
 * such as [toggleBold].
 *
 * @see setHtml
 * @see subscribeToStates
 * @see addCss
 * @see addScript
 */
class RichHtmlEditorWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : WebView(context, attrs, defStyleAttr) {

    private var keepKeyboardOpenedOnConfigurationChanged: Boolean = false

    private val documentInitializer = DocumentInitializer()
    private val contentSecurityPolicyInjector = ContentSecurityPolicyInjector()

    //region JsLifecycleAwareExecutor
    private val stateSubscriber = StateSubscriber(this)
    private val htmlSetter = HtmlSetter(this)
    private val spellCheckHtmlSetter = SpellCheckHtmlSetter(this)
    private val jsExecutor = JsExecutor(this)
    private val scriptCssInjector = ScriptCssInjector(this)
    private val keyboardOpener = KeyboardOpener(this)
    //endregion

    // Always list all JsLifecycleAwareExecutor so we can determine when everything is done loading
    private val hasLoadedAllJsExecutors = combine(
        stateSubscriber.isWaitingForDom,
        htmlSetter.isWaitingForDom,
        spellCheckHtmlSetter.isWaitingForDom,
        jsExecutor.isWaitingForDom,
        scriptCssInjector.isWaitingForDom,
        keyboardOpener.isWaitingForDom,
    ) { isWaitingForDomList ->
        isWaitingForDomList.all { it.not() }
    }

    private val jsBridgeJob = Job()
    private val jsBridge = JsBridge(
        coroutineScope = CoroutineScope(CoroutineName("JsBridgeCoroutine") + jsBridgeJob),
        jsExecutor = jsExecutor,
        notifyExportedHtml = ::notifyExportedHtml,
        requestRectangleOnScreen = ::requestRectangleOnScreen,
        updateWebViewHeight = ::updateWebViewHeight,
    )

    @OptIn(DelicateCoroutinesApi::class)
    private val htmlExportCoroutineScope = CoroutineScope(newSingleThreadContext("HtmlExportCoroutine"))

    /**
     * Flow that is notified everytime a subscribed [EditorStatuses] is updated.
     *
     * You can use this flow to listen to subscribed [EditorStatuses] and update your toolbar's UI accordingly to show which
     * formatting is enabled on the current selection.
     *
     * @see subscribeToStates
     */
    val editorStatusesFlow: SharedFlow<EditorStatuses> by jsBridge::editorStatusesFlow

    /**
     * Describes if the content of the editor is empty or not.
     *
     * With some user inputs, the editor could visually look empty but still have a <br> or other tags inside it. In this case
     * [isEmptyFlow] will still return false, so this value might not be suited for all usages.
     *
     * The flow is initialized to the value `null` until it receives its very first value from the javascript observer and won't
     * ever become `null` again.
     *
     * If the flow emits a new value it will always be different than the previous value, i.e. it's already distinctUntilChanged
     * by nature.
     */
    val isEmptyFlow: StateFlow<Boolean?> by jsBridge::isEmptyFlow

    private var htmlExportCallback: MutableList<((html: String) -> Unit)> = mutableListOf()

    private val htmlExportMutex = Mutex()

    init {
        @SuppressLint("SetJavaScriptEnabled")
        settings.javaScriptEnabled = true
        isFocusableInTouchMode = true // Else the WebView can't be written in

        webViewClient = RichHtmlEditorWebViewClient(::notifyPageHasLoaded)

        withSpellCheck(true)

        addJavascriptInterface(jsBridge, "editor")

        stateSubscriber.executeWhenDomIsLoaded(null)

        val template = context.readAsset("editor_template.html")
        super.loadDataWithBaseURL("", template, "text/html", "UTF-8", null)
    }

    /**
     * Sets the HTML content that will be displayed inside of the editor.
     *
     * @param html A string containing the HTML content to be set.
     */
    fun setHtml(html: String) = htmlSetter.executeWhenDomIsLoaded(html)

    /**
     * Restricts what the editor's document can load with a Content Security Policy, for example `"style-src 'unsafe-inline'"`
     * to block every stylesheet loaded from a URL, even one `@import`ed by the HTML given to [setHtml].
     *
     * The editor applies the policy before inserting any HTML or injecting any tag, so the policy covers all of them. Call this
     * method right after creating the editor because it throws once the editor's page has loaded.
     *
     * @param policy The policy's directives, written like the value of a `Content-Security-Policy` header.
     */
    fun setContentSecurityPolicy(policy: String) = contentSecurityPolicyInjector.setPolicy(policy)

    /**
     * Subscribes to a subset of states, ensuring that [editorStatusesFlow] triggers only when at least one of the specified
     * states changes. By default, when this method is never called, all available [StatusCommand] will be subscribed to.
     *
     * @param subscribedStates A set of [StatusCommand] to subscribe to. If `null`, all available [StatusCommand] will be
     * subscribed to.
     */
    fun subscribeToStates(subscribedStates: Set<StatusCommand>?) = stateSubscriber.executeWhenDomIsLoaded(subscribedStates)


    /**
     * Injects a custom CSS tag into the `<head>` of the editor template.
     *
     * This method can be called repeatedly to add multiple tags. You don't need to wait for the [WebView]'s content to load. If
     * the [WebView]'s content hasn't finished loading, the method will wait and inject the tag once the page is ready. If the
     * page has already loaded, it injects the tag immediately.
     *
     * The content string to inject can span multiple lines and include any character, such as backquotes, backslashes,
     * dollar signs, and more.
     *
     * @param id The id to use for this new element. The id doesn't need to be escaped, this method will handle this automatically.
     * If an element with the same id already exists, it will replace the previous element with this new one.
     */
    fun addCss(css: String, id: String? = null) {
        scriptCssInjector.executeWhenDomIsLoaded(CodeInjection(type = InjectionType.CSS, code = css, id = id))
    }

    /**
     * Injects a custom script tag into the `<head>` of the editor template.
     *
     * This method can be called repeatedly to add multiple tags. You don't need to wait for the [WebView]'s content to load. If
     * the [WebView]'s content hasn't finished loading, the method will wait and inject the tag once the page is ready. If the
     * page has already loaded, it injects the tag immediately.
     *
     * The content string to inject can span multiple lines and include any character, such as backquotes, backslashes,
     * dollar signs, and more.
     *
     * The html loaded with [initEditor] is not guaranteed to be loaded inside the editor by the time this injected script is
     * loaded.
     *
     * @param id The id to use for this new element. The id doesn't need to be escaped, this method will handle this automatically.
     * If an element with the same id already exists, it will replace the previous element with this new one.
     */
    fun addScript(script: String, id: String? = null) {
        scriptCssInjector.executeWhenDomIsLoaded(CodeInjection(type = InjectionType.SCRIPT, code = script, id = id))
    }

    /**
     * Executes a JavaScript method inside the editor webview.
     *
     * This method suspends until all editor setup scripts are executed. This is useful for when you want to call a method from a
     * custom script, and you want to make sure the script is loaded before calling it.
     *
     * If [executeJsMethodWhenEditorIsSetup] is called when the editor is already setup, [jsExecutableMethod] will be executed immediately.
     *
     * Setting up the editor requires to load or execute multiple scripts. Some scripts are loaded by default by the editor for it
     * to function correctly, while other scripts are loaded by the user in order to customize the behavior of the editor webview.
     */
    suspend fun executeJsMethodWhenEditorIsSetup(jsExecutableMethod: JsExecutableMethod) {
        hasLoadedAllJsExecutors.first { it }
        jsExecutor.executeImmediately(jsExecutableMethod)
    }

    /**
     * Injects a custom attribute to the editor div to activate/deactivate spellchecking. By default, spellcheck is activated.
     */
    fun withSpellCheck(enable: Boolean) = spellCheckHtmlSetter.executeWhenDomIsLoaded(enable)

    fun toggleBold() = jsBridge.toggleBold()
    fun toggleItalic() = jsBridge.toggleItalic()
    fun toggleStrikeThrough() = jsBridge.toggleStrikeThrough()
    fun toggleUnderline() = jsBridge.toggleUnderline()
    fun toggleOrderedList() = jsBridge.toggleOrderedList()
    fun toggleUnorderedList() = jsBridge.toggleUnorderedList()
    fun toggleSubscript() = jsBridge.toggleSubscript()
    fun toggleSuperscript() = jsBridge.toggleSuperscript()
    fun removeFormat() = jsBridge.removeFormat()
    fun justify(justification: Justification) = jsBridge.justify(justification)
    fun indent() = jsBridge.indent()
    fun outdent() = jsBridge.outdent()
    fun setTextColor(@ColorInt color: Int) = jsBridge.setTextColor(JsColor(color))
    fun setTextBackgroundColor(@ColorInt color: Int) = jsBridge.setTextBackgroundColor(JsColor(color))

    /**
     * Updates the font size of the text.
     *
     * @param fontSize The new size of the text. This value's range constraint comes from the JavaScript `execCommand` method
     * called with the argument `fontSize`.
     */
    fun setFontSize(@IntRange(from = FONT_MIN_SIZE, to = FONT_MAX_SIZE) fontSize: Int) = jsBridge.setFontSize(fontSize)
    fun undo() = jsBridge.undo()
    fun redo() = jsBridge.redo()
    fun createLink(displayText: String?, url: String) = jsBridge.createLink(displayText?.takeIf { it.isNotBlank() }, url)
    fun unlink() = jsBridge.unlink()

    /**
     * Retrieves the text selected by the user in the editor.
     *
     * It executes a JavaScript function to retrieve the user selection in the editor.
     * It is a suspend function because it waits for the asynchronous execution of evaluateJavascript.
     * This method execute immediately, it doesn't wait for all scripts (js, css...) to be loaded.
     *
     * @return A string containing the selected text, or an empty string if nothing is selected.
     */
    suspend fun getSelectedText(): String {
        val selectedText = CompletableDeferred<String>()
        evaluateJavascript("globalThis.getSelection().toString()") { value ->
            selectedText.complete(Json.decodeFromString(value))
        }
        return selectedText.await()
    }

    /**
     * Notifies the [RichHtmlEditorWebView] to setup the editor.
     *
     * This method is only required if you want to use your own custom WebViewClient. To use your own custom WebViewClient call
     * this method inside [WebViewClient.onPageFinished] of your [WebViewClient] so the editor can setup itself correctly.
     */
    fun notifyPageHasLoaded() {
        // Injects the policy before everything else because a meta CSP only covers what the document loads after it.
        // Otherwise, the HTML inserted by the htmlSetter could load what the policy forbids.
        contentSecurityPolicyInjector.notifyPageHasLoaded(this)
        documentInitializer.setupDocument(this)

        stateSubscriber.notifyDomLoaded()
        htmlSetter.notifyDomLoaded()
        spellCheckHtmlSetter.notifyDomLoaded()
        jsExecutor.notifyDomLoaded()
        scriptCssInjector.notifyDomLoaded()
        keyboardOpener.notifyDomLoaded()
    }

    fun requestFocusAndOpenKeyboard() {
        keepKeyboardOpenedOnConfigurationChanged = true
        keyboardOpener.executeWhenDomIsLoaded(Unit)
    }

    fun exportHtml(resultCallback: (html: String) -> Unit) {
        htmlExportCoroutineScope.launch {
            htmlExportMutex.withLock {
                val notYetRunning = htmlExportCallback.isEmpty()
                htmlExportCallback.add(resultCallback)
                Dispatchers.Main {
                    if (notYetRunning) jsExecutor.executeWhenDomIsLoaded(JsExecutableMethod("exportHtml"))
                }
            }
        }
    }

    override fun onSaveInstanceState(): Parcelable {
        val superState = super.onSaveInstanceState()
        return bundleOf(
            KEYBOARD_SHOULD_REOPEN_KEY to keepKeyboardOpenedOnConfigurationChanged,
            SUPER_STATE_KEY to superState,
        )
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        (state as Bundle?)?.getBoolean(KEYBOARD_SHOULD_REOPEN_KEY)?.let { keepKeyboardOpenedOnConfigurationChanged = it }
        super.onRestoreInstanceState(state?.getParcelableCompat(SUPER_STATE_KEY, AbsSavedState::class.java))
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (focused) {
            jsExecutor.executeWhenDomIsLoaded(JsExecutableMethod("requestFocus"))
            if (keepKeyboardOpenedOnConfigurationChanged) keyboardOpener.executeWhenDomIsLoaded(Unit)
        } else {
            keepKeyboardOpenedOnConfigurationChanged = false
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        keyboardOpener.removePendingListener()
        jsBridgeJob.cancel()
    }

    private fun notifyExportedHtml(html: String) {
        htmlExportCoroutineScope.launch {
            htmlExportMutex.withLock {
                Dispatchers.Main {
                    htmlExportCallback.forEach { it.invoke(html) }
                }
                htmlExportCallback.clear()
            }
        }
    }

    private fun requestRectangleOnScreen(left: Int, top: Int, right: Int, bottom: Int) {
        val density: Float = resources.displayMetrics.density

        requestRectangleOnScreen(
            Rect(
                (left * density).roundToInt(),
                (top * density).roundToInt(),
                (right * density).roundToInt(),
                (bottom * density).roundToInt(),
            ),
        )
    }

    private fun updateWebViewHeight(newHeight: Int) {
        updateLayoutParams<ViewGroup.LayoutParams> {
            height = newHeight
        }
    }

    // Prevent scrolling bug that makes the editor twitch
    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) = Unit

    @Deprecated(
        "Use setHtml() instead to initialize the editor with the desired HTML content.",
        ReplaceWith("setHtml()", "com.infomaniak.lib.richhtmleditor")
    )
    override fun loadUrl(url: String) = unsupported()

    @Deprecated(
        "Use setHtml() instead to initialize the editor with the desired HTML content.",
        ReplaceWith("setHtml()", "com.infomaniak.lib.richhtmleditor")
    )
    override fun loadUrl(url: String, additionalHttpHeaders: MutableMap<String, String>) = unsupported()

    @Deprecated(
        "Use setHtml() instead to initialize the editor with the desired HTML content.",
        ReplaceWith("setHtml()", "com.infomaniak.lib.richhtmleditor")
    )
    override fun loadData(data: String, mimeType: String?, encoding: String?) = unsupported()

    @Deprecated(
        "Use setHtml() instead to initialize the editor with the desired HTML content.",
        ReplaceWith("setHtml()", "com.infomaniak.lib.richhtmleditor")
    )
    override fun loadDataWithBaseURL(baseUrl: String?, data: String, mimeType: String?, encoding: String?, historyUrl: String?) {
        unsupported()
    }

    private fun unsupported() {
        throw UnsupportedOperationException("Use setHtml() instead")
    }

    companion object {
        // The id of this HTML tag is shared across multiple files and needs to remain the same
        const val EDITOR_ID = "editor"

        private const val KEYBOARD_SHOULD_REOPEN_KEY = "keyboardShouldReopen"
        private const val SUPER_STATE_KEY = "superState"
    }
}
