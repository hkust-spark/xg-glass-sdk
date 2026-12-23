# Optional Pre-Capture Hint Hook

`PreCaptureHintGlassesClient` is an optional wrapper around any `GlassesClient`. When a photo is requested or a video stream starts, it asks a hook supplied by the app for a hint about the place, for example whether a venue restricts cameras or recording. The app decides whether and how to show the hint.

The SDK does not include a hook and is not tied to any data source. Any adapter that implements `PreCaptureHintHook` can plug in.

## Guardrails

- **Off by default.** Hints only run when the app wraps its client and passes a `hook`. With `hook = null` the wrapper behaves exactly like the wrapped client. No `GlassesClient` or device adapter changes.
- **Never blocks capture.** `capturePhoto` and `startVideoStream` start the lookup in the background and call the wrapped client right away. The lookup runs on `Dispatchers.Default` by default, so a hook that blocks its thread does not delay capture even when `scope` runs on the main thread, such as Android's `lifecycleScope`. Each lookup is limited by `hintTimeoutMs` (default 2,000 ms). Because capture is never held up, a slow hint may arrive just after the photo is taken. Apps that want the hint earlier can call `requestHint(action)`.
- **The app provides the location.** The SDK never reads the device location and never asks for location permission. The app passes a `suspend` `locationProvider`, which is called once per lookup so the location is fresh. It shares the same `hintTimeoutMs` budget as the hook.
- **"No information", not "allowed".** If nothing is found, no location is available, the lookup fails, or it times out, the result is `PreCaptureHint.NoInformation`. A missing rule is never reported as allowed.

## Results

The hook returns structured facts, so the app can write the message in its own language and fit it to the screen:

- `PreCaptureHint.Found(placeName, rule, details, sourceUrl)`, where `rule` is `CaptureRule.ALLOWED`, `CaptureRule.RESTRICTED`, or `CaptureRule.PROHIBITED`, and `details` is the source's own wording when available.
- `PreCaptureHint.NoInformation`.

## Usage

```kotlin
val client = PreCaptureHintGlassesClient(
    delegate = glasses,
    hook = myHintHook, // implements PreCaptureHintHook
    locationProvider = { appLocation.awaitFreshFix() }, // supplied by the app
    onHint = { context, hint ->
        when (hint) {
            is PreCaptureHint.Found -> showHint(hint.placeName, hint.rule, hint.details, hint.sourceUrl)
            else -> Unit // NoInformation: no rule is known, which never means "allowed"
        }
    },
    scope = lifecycleScope,
)

// Capture works as before and is never delayed by the hint.
val photo = client.capturePhoto()

// Or ask earlier, for example when the capture screen opens.
val earlyHint = client.requestHint(CaptureAction.PHOTO)
```

`onHint` runs on the hint dispatcher, not necessarily the main thread. Switch to the main thread before updating UI if needed. Exceptions thrown by `onHint` are ignored.

## Plugging in an adapter

An adapter implements one function:

```kotlin
class MyRuleSourceHook(/* source client, cache */) : PreCaptureHintHook {
    override suspend fun hint(context: PreCaptureContext): PreCaptureHint {
        val location = context.location ?: return PreCaptureHint.NoInformation
        // Look up the place at location, then return Found(...) or NoInformation.
        return PreCaptureHint.NoInformation
    }
}
```

Adapters should return quickly, cache nearby data where possible, and return `PreCaptureHint.NoInformation` when they have no rule for the place. See issue #98 for the discussion behind this API.
