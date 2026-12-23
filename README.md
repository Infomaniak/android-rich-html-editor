# Infomaniak Rich HTML Editor

![maven.infomaniak.app](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Fmaven.infomaniak.app%2Freleases%2Fcom%2Finfomaniak%2Frichhtmleditor%2Fandroid-rich-html-editor%2Fmaven-metadata.xml&label=maven.infomaniak.app)

The **Infomaniak Rich HTML Editor** is an Android library designed to display HTML and easily modify it on the fly. It relies on
the power of the `contenteditable` HTML attribute inside a WebView.


<img src="assets/android-sample.png" alt="Android sample app" style="height: 400px; width: auto;">

Looking for an iOS or macOS equivalent? Check out the Swift version of this editor here: [Infomaniak/swift-rich-html-editor](https://github.com/Infomaniak/swift-rich-html-editor)

## ✍️ About

### Dev

To modify the library, don't forget to update the [api.txt](rich-html-editor/metalavaApi/api.txt) file with metalava's gradle task `./gradlew metalavaGenerateSignatureRelease`

### Features

- **HTML Content Editing**: Full support for viewing and editing HTML content directly.
- **Wide range of formatting commands**: Many commands are available to format text, from simple commands like bold to more
  advanced ones like link creation.
- **Useful API to control the editor**: It lets you:
    - Listen to format option's activated status when the cursor moves around the html content
    - Add custom css to the editor
    - Add custom scripts to the editor

### Installation

Add to _build.gradle_:

```groovy
allprojects {
    repositories {
        ...
        maven { url 'https://maven.infomaniak.app/releases' }
        ...
    }
}
```

or _build.gradle.kts_:

```kts
dependencyResolutionManagement {
    repositories {
        ...
        maven(url = "https://maven.infomaniak.app/releases")
        ...
    }
}
```

Using version catalog:

```toml
rich-html-editor = { module = "com.infomaniak.richhtmleditor:android-rich-html-editor", version.ref = "richHtmlEditorVersion" }
```

Directly inside gradle dependencies:

```gradle
dependencies {
    implementation "com.infomaniak.richhtmleditor:android-rich-html-editor:$richHtmlEditorVersion"
}
```

#### JitPack

The library is still available on [JitPack](https://jitpack.io/#Infomaniak/android-rich-html-editor) for existing consumers.
Add the JitPack repository:

```groovy
allprojects {
    repositories {
        ...
        maven { url 'https://jitpack.io' }
        ...
    }
}
```

Then depend on it using its GitHub coordinates and a released tag as version:

```gradle
dependencies {
    implementation "com.github.Infomaniak:android-rich-html-editor:$richHtmlEditorVersion"
}
```

## ⚙️ Usage

### Simplest usage

In your layout:

```xml
<com.infomaniak.lib.richhtmleditor.RichHtmlEditorWebView
        android:id="@+id/editor"
        android:layout_width="match_parent"
        android:layout_height="match_parent"/>
```

In your fragment:

```kt
val html = """
<html>
    <body>
        <h1>Hello World</h1>
    </body>
</html>
""".trimMargin()
editor.setHtml(html)
```

### Change format and reacte to its changes

Add a button to your xml:

```xml
<Button
        android:id="@+id/boldButton"
        android:text="Bold"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content" />
```

Set a click listener on the button to apply the associated format and modify the appearance of the button to report the status
where the cursor is placed:

```kt
boldButton.setOnClickListener { editor.toggleBold() }

viewLifecycleOwner.lifecycleScope.launch {
    editor.editorStatusesFlow.collect {
        // Update your button's activation status how you prefer. If you have provided
        // an activated state color for your button, you can do the following:
        boldButton.isActivated = it.isBold
    }
}
```

> [!TIP]
> If you want to listen to the status changes of a format, do not forget to subscribe to it as described in the following 
> [Subscribe to format states](#subscribeToStates) section.

### <a name="subscribeToStates"></a>Subscribe to format states

You can subscribe only to the states that are relevant to you. This way, the flow will update its value only when at least one of 
your subscribed states changes.

```kt
editor.subscribeToStates(setOf(StatusCommand.BOLD, StatusCommand.ITALIC))
```

> [!NOTE]
> By default, when `subscribeToStates()` is never called, all available StatusCommand will be subscribed to.
> 
> You can subscribe to all possible states by passing in `null`
> ```kt
> editor.subscribeToStates(null)
> ```

### Add custom css or script to the editor

You can add your own css to stylize your editor to your liking or you can add scripts to develop your own advanced
functionalities. To do so, the editor exposes two easy to use methods.

```kt
editor.apply {
    addCss("div { padding: 8px }")
    addScript("document.body.style['background'] = '#00FFFF'")
}
```

### Execute JavaScript after all the editor and its scripts are set up

You might want to define some custom scripts that exposes functions for you to call later on in your logic. If you need to make
sure the script is loaded before calling its methods, use `executeJsMethodWhenEditorIsSetup()`

```kt
// When setting up the editor add a script that will be loaded inside the <head> 
editor.addScript(
  """
  function setBackground(color) {
      document.body.style['background'] = color
  }
  """.trimIndent()
)
```

```kt
// When you need to execute the method from the above script inside some logic or button click
editor.executeJsMethodWhenEditorIsSetup(JsExecutableMethod("setBackground", "#00FFFF"))
```

### Use a custom WebViewClient with the editor

To safely use your own WebViewClient instance with the editor, you have to call the
RichHtmlEditorWebView's `notifyPageHasLoaded()` inside your custom WebViewClient's `onPageFinished()` callback.

### Restrict what the editor can load

To restrict what the editor's content can load, set a Content Security Policy right after creating the editor. The editor
applies it before inserting any HTML, so the policy also covers the HTML given to `setHtml()`.

```kt
// Blocks every stylesheet loaded from a URL, even one @imported by the editor's content
editor.setContentSecurityPolicy("style-src 'unsafe-inline'")
```

### Activate/Deactivate spellcheck

Spellcheck is activated by default but if you don't want to have any spellcheck done on the editor content,
you can do that by doing so.

### Acces the editor element inside the DOM

If you need to access the editor inside your custom javascript code, you can call the globally available `getEditor()` method.
This is the prefered way over trying to access the div of the editor by its ID directly.

### Retreive user selection

If you need to retrieve the user selection inside the editor, you can call the `getSelectedText` method.
This returns the selected text in a String. If the user didn't select anything, an empty string will be returned.

### More advanced features

For more advanced features, take a look at the [sample project](sample) or
the [Infomaniak Mail app](https://github.com/Infomaniak/android-kMail) that uses this rich html editor.

## 📖 Documentation

Useful methods and classes inside the project are documented with KDoc.

## 🔍 Sample Projects

You can find a sample project in the [sample](sample) folder.

## 📱 Apps using the rich html editor

<a href="https://github.com/Infomaniak/android-kMail">
    <img src="assets/infomaniak-mail.webp" style="max-height: 300px; width: auto;" alt="Find App">
</a>

[Infomaniak Mail](https://github.com/Infomaniak/android-kMail) allows you to manage your Infomaniak addresses in a completely
secure environment.
