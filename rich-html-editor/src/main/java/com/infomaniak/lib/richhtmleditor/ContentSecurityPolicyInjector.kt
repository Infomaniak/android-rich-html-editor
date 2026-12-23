/*
 * Infomaniak Rich HTML Editor - Android
 * Copyright (C) 2026 Infomaniak Network SA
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

import android.webkit.WebView

internal class ContentSecurityPolicyInjector {

    private var policy: String? = null
    private var hasPageLoaded = false

    fun setPolicy(policy: String) {
        check(!hasPageLoaded) { "The Content Security Policy must be set before the editor's page loads" }
        this.policy = policy
    }

    fun notifyPageHasLoaded(webView: WebView) {
        hasPageLoaded = true
        policy?.let(webView::injectContentSecurityPolicy)
    }
}
