package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Engine-agnostic ES5-compatible browser DOM scripts executed inside either JavaFX {@code WebView}
 * or Chromium CDP via {@code Runtime.evaluate}. Every script returns a serialized JSON string so
 * callers parse identical payloads across engines.
 */
final class WebAutoDomScript {

    private static final String HELPERS_JS = """
            function __waTrim(s) {
                return (s == null) ? '' : String(s).replace(/\\s+/g, ' ').trim();
            }
            function __waIsVisible(el) {
                if (!el || !el.isConnected) { return false; }
                try {
                    var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
                    if (style) {
                        if (style.display === 'none' || style.visibility === 'hidden') { return false; }
                        if (parseFloat(style.opacity) === 0) { return false; }
                    }
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    if (rect && rect.width > 0 && rect.height > 0) { return true; }
                    return el.getClientRects ? el.getClientRects().length > 0 : false;
                } catch (e) {
                    return true;
                }
            }
            function __waIsPassword(el) {
                if (!el || !el.tagName) { return false; }
                var tag = el.tagName.toUpperCase();
                if (tag === 'INPUT' && String(el.type || '').toLowerCase() === 'password') {
                    return true;
                }
                var ac = el.getAttribute ? __waTrim(el.getAttribute('autocomplete')).toLowerCase() : '';
                if (ac === 'current-password' || ac === 'new-password' || ac === 'one-time-code') {
                    return true;
                }
                try {
                    var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
                    if (style && style.webkitTextSecurity && style.webkitTextSecurity !== 'none') {
                        return true;
                    }
                } catch (ignored) {}
                return false;
            }
            function __waQuerySelectorShadow(root, selector) {
                if (!root || !root.querySelector) { return null; }
                var found = root.querySelector(selector);
                if (found) { return found; }
                var all = root.querySelectorAll ? root.querySelectorAll('*') : [];
                for (var i = 0; i < all.length; i++) {
                    var sr = all[i].shadowRoot;
                    if (sr) {
                        var nested = __waQuerySelectorShadow(sr, selector);
                        if (nested) { return nested; }
                    }
                }
                return null;
            }
            function __waQueryAllDeep(root, selector, out) {
                if (!root || !root.querySelectorAll) { return; }
                var items = root.querySelectorAll(selector);
                for (var i = 0; i < items.length; i++) { out.push(items[i]); }
                var all = root.querySelectorAll('*');
                for (var j = 0; j < all.length; j++) {
                    if (all[j].shadowRoot) {
                        __waQueryAllDeep(all[j].shadowRoot, selector, out);
                    }
                }
            }
            function __waLabelFor(el) {
                if (!el) { return ''; }
                var aria = el.getAttribute ? __waTrim(el.getAttribute('aria-label')) : '';
                if (aria) { return aria; }
                var labelledBy = el.getAttribute ? __waTrim(el.getAttribute('aria-labelledby')) : '';
                if (labelledBy) {
                    var ids = labelledBy.split(/\\s+/);
                    var parts = [];
                    for (var i = 0; i < ids.length; i++) {
                        var ref = document.getElementById(ids[i]);
                        if (ref) { parts.push(__waTrim(ref.innerText || ref.textContent)); }
                    }
                    var joined = __waTrim(parts.join(' '));
                    if (joined) { return joined; }
                }
                if (el.id && document.querySelector) {
                    try {
                        var escapedId = (window.CSS && typeof CSS.escape === 'function')
                            ? CSS.escape(el.id)
                            : el.id.replace(/[^A-Za-z0-9_-]/g, '');
                        if (escapedId) {
                            var lbl = document.querySelector('label[for="' + escapedId + '"]');
                            if (lbl) {
                                var lt = __waTrim(lbl.innerText || lbl.textContent);
                                if (lt) { return lt; }
                            }
                        }
                    } catch (ignored) {}
                }
                if (el.closest) {
                    var parentLabel = el.closest('label');
                    if (parentLabel) {
                        var pt = __waTrim(parentLabel.innerText || parentLabel.textContent);
                        if (pt) { return pt; }
                    }
                }
                var ph = el.getAttribute ? __waTrim(el.getAttribute('placeholder')) : '';
                if (ph) { return ph; }
                var title = el.getAttribute ? __waTrim(el.getAttribute('title')) : '';
                if (title) { return title; }
                var alt = el.getAttribute ? __waTrim(el.getAttribute('alt')) : '';
                if (alt) { return alt; }
                return '';
            }
            function __waElementText(el) {
                if (!el) { return ''; }
                var tag = el.tagName ? el.tagName.toUpperCase() : '';
                if (tag === 'INPUT') {
                    var t = String(el.type || '').toLowerCase();
                    if (t === 'button' || t === 'submit' || t === 'reset') {
                        return __waTrim(el.value);
                    }
                }
                return __waTrim(el.innerText || el.textContent);
            }
            function __waResolve(target) {
                if (!target || typeof target !== 'string') { return null; }
                var t = target.trim();
                if (!t) { return null; }
                if (/^e\\d+$/i.test(t)) {
                    var store = window.__webauto_refs;
                    var el = (store && store.map) ? store.map[t.toLowerCase()] : null;
                    return (el && el.isConnected) ? el : null;
                }
                if (t.indexOf('xpath=') === 0) {
                    var expr = t.substring(6);
                    var res = document.evaluate(expr, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null);
                    return res ? res.singleNodeValue : null;
                }
                if (t.indexOf('text=') === 0) {
                    var matches = __waResolveAllByText(t.substring(5));
                    return matches.length > 0 ? matches[0] : null;
                }
                return __waQuerySelectorShadow(document, t);
            }
            function __waResolveAllByText(rawNeedle) {
                var needle = __waTrim(rawNeedle).toLowerCase();
                if (!needle) { return []; }
                var candidates = [];
                __waQueryAllDeep(document, 'button, a[href], input, select, textarea, [role="button"], [role="link"], label, summary, [tabindex]', candidates);
                var exact = [];
                var partial = [];
                for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    if (!__waIsVisible(c)) { continue; }
                    var texts = [
                        __waElementText(c),
                        __waLabelFor(c),
                        c.getAttribute ? __waTrim(c.getAttribute('aria-label')) : '',
                        c.getAttribute ? __waTrim(c.getAttribute('placeholder')) : ''
                    ];
                    var hitExact = false;
                    var hitPartial = false;
                    for (var j = 0; j < texts.length; j++) {
                        var v = texts[j].toLowerCase();
                        if (!v) { continue; }
                        if (v === needle) { hitExact = true; break; }
                        if (v.indexOf(needle) >= 0) { hitPartial = true; }
                    }
                    if (hitExact) { exact.push(c); }
                    else if (hitPartial) { partial.push(c); }
                }
                return exact.length > 0 ? exact.concat(partial) : partial;
            }
            function __waSetNativeValue(el, nextValue) {
                var tag = el.tagName ? el.tagName.toUpperCase() : '';
                if (tag === 'INPUT' || tag === 'TEXTAREA') {
                    var proto = (tag === 'INPUT')
                        ? (window.HTMLInputElement && window.HTMLInputElement.prototype)
                        : (window.HTMLTextAreaElement && window.HTMLTextAreaElement.prototype);
                    var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
                    if (desc && typeof desc.set === 'function') {
                        desc.set.call(el, nextValue);
                    } else {
                        el.value = nextValue;
                    }
                    try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (ignored) {}
                    try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (ignored) {}
                    return true;
                }
                if (el.isContentEditable || (el.getAttribute && el.getAttribute('contenteditable') === 'true')) {
                    el.textContent = nextValue;
                    try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (ignored) {}
                    return true;
                }
                return false;
            }
            function __waMakeKeyProps(key) {
                var k = String(key || '');
                var code = k;
                var vk = 0;
                if (k === 'Enter' || k === 'Return') { k = 'Enter'; code = 'Enter'; vk = 13; }
                else if (k === 'Tab') { code = 'Tab'; vk = 9; }
                else if (k === 'Escape' || k === 'Esc') { k = 'Escape'; code = 'Escape'; vk = 27; }
                else if (k === 'Backspace') { code = 'Backspace'; vk = 8; }
                else if (k === 'ArrowDown' || k === 'Down') { k = 'ArrowDown'; code = 'ArrowDown'; vk = 40; }
                else if (k === 'ArrowUp' || k === 'Up') { k = 'ArrowUp'; code = 'ArrowUp'; vk = 38; }
                else if (k === 'ArrowLeft' || k === 'Left') { k = 'ArrowLeft'; code = 'ArrowLeft'; vk = 37; }
                else if (k === 'ArrowRight' || k === 'Right') { k = 'ArrowRight'; code = 'ArrowRight'; vk = 39; }
                else if (k === ' ' || k === 'Space') { k = ' '; code = 'Space'; vk = 32; }
                else if (k.length === 1) { vk = k.toUpperCase().charCodeAt(0); }
                return { key: k, code: code, keyCode: vk, which: vk, bubbles: true, cancelable: true };
            }
            """;

    private WebAutoDomScript() {
    }

    static String pageInfoScript() {
        return """
                (function () {
                    return JSON.stringify({
                        url: String(window.location ? window.location.href : ''),
                        title: String(document && document.title ? document.title : ''),
                        readyState: String(document && document.readyState ? document.readyState : '')
                    });
                })();
                """;
    }

    static String snapshotScript(int maxElements, int maxTextChars, boolean redactPasswords) {
        return "(function () {\n"
                + HELPERS_JS
                + "var MAX_EL = " + maxElements + ";\n"
                + "var MAX_TXT = " + maxTextChars + ";\n"
                + "var REDACT = " + redactPasswords + ";\n"
                + """
                    var selector = 'a[href], button, input:not([type="hidden"]), select, textarea, summary, [role="button"], [role="link"], [role="textbox"], [role="checkbox"], [role="radio"], [role="combobox"], [role="tab"], [role="menuitem"], [contenteditable="true"], [tabindex]';
                    var raw = [];
                    __waQueryAllDeep(document, selector, raw);
                    var seenSet = (typeof Set === 'function') ? new Set() : null;
                    var seenArr = seenSet ? null : [];
                    var map = Object.create(null);
                    var items = [];
                    var nextRef = 1;
                    for (var i = 0; i < raw.length && items.length < MAX_EL; i++) {
                        var el = raw[i];
                        if (!el) { continue; }
                        if (seenSet) {
                            if (seenSet.has(el)) { continue; }
                            seenSet.add(el);
                        } else {
                            if (seenArr.indexOf(el) >= 0) { continue; }
                            seenArr.push(el);
                        }
                        if (!__waIsVisible(el)) { continue; }
                        var ref = 'e' + (nextRef++);
                        map[ref] = el;
                        var rect = el.getBoundingClientRect();
                        var entry = {
                            ref: ref,
                            tag: el.tagName ? el.tagName.toLowerCase() : '',
                            rect: {
                                x: Math.round(rect.left + (rect.width / 2)),
                                y: Math.round(rect.top + (rect.height / 2)),
                                w: Math.round(rect.width),
                                h: Math.round(rect.height)
                            }
                        };
                        var role = el.getAttribute ? __waTrim(el.getAttribute('role')) : '';
                        if (role) { entry.role = role; }
                        var tagUp = el.tagName ? el.tagName.toUpperCase() : '';
                        if (tagUp === 'INPUT') {
                            entry.type = String(el.type || 'text').toLowerCase();
                        }
                        if (el.id) { entry.id = String(el.id); }
                        var nameAttr = el.getAttribute ? __waTrim(el.getAttribute('name')) : '';
                        if (nameAttr) { entry.name = nameAttr; }
                        var lbl = __waLabelFor(el);
                        if (lbl) { entry.label = lbl.substring(0, 120); }
                        var text = __waElementText(el);
                        if (text && tagUp !== 'SELECT') { entry.text = text.substring(0, 120); }
                        var ph = el.getAttribute ? __waTrim(el.getAttribute('placeholder')) : '';
                        if (ph) { entry.placeholder = ph.substring(0, 80); }
                        if (tagUp === 'INPUT' || tagUp === 'TEXTAREA' || tagUp === 'SELECT') {
                            var inputType = tagUp === 'INPUT' ? String(el.type || 'text').toLowerCase() : '';
                            if (inputType === 'checkbox' || inputType === 'radio') {
                                entry.checked = !!el.checked;
                            } else if (tagUp === 'SELECT' && el.options && el.selectedIndex >= 0) {
                                var opt = el.options[el.selectedIndex];
                                entry.value = opt ? __waTrim(opt.text || opt.value) : String(el.value || '');
                            } else if (__waIsPassword(el) && REDACT) {
                                entry.value = el.value ? '***' : '';
                            } else if (el.value) {
                                entry.value = String(el.value).substring(0, 160);
                            }
                        }
                        if (el.disabled) { entry.disabled = true; }
                        if (tagUp === 'A') {
                            var href = el.getAttribute('href');
                            if (href) { entry.href = String(href).substring(0, 200); }
                        }
                        items.push(entry);
                    }
                    window.__webauto_refs = { map: map, createdAt: Date.now() };
                    var bodyText = '';
                    if (document && document.body) {
                        bodyText = __waTrim(document.body.innerText || document.body.textContent || '');
                        if (bodyText.length > MAX_TXT) {
                            bodyText = bodyText.substring(0, MAX_TXT);
                        }
                    }
                    return JSON.stringify({
                        url: String(window.location ? window.location.href : ''),
                        title: String(document && document.title ? document.title : ''),
                        readyState: String(document && document.readyState ? document.readyState : ''),
                        scrollY: Math.round(window.scrollY || window.pageYOffset || 0),
                        scrollHeight: Math.round((document.documentElement && document.documentElement.scrollHeight) || (document.body && document.body.scrollHeight) || 0),
                        viewportWidth: Math.round(window.innerWidth || 0),
                        viewportHeight: Math.round(window.innerHeight || 0),
                        elementCount: items.length,
                        elements: items,
                        text: bodyText
                    });
                })();
                """;
    }

    static String clickScript(String target, boolean performDomClick) {
        return "(function () {\n"
                + HELPERS_JS
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var DO_CLICK = " + performDomClick + ";\n"
                + """
                    var el = __waResolve(TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    if (el.disabled) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    try { el.scrollIntoView({ block: 'center', inline: 'center' }); }
                    catch (e) { try { el.scrollIntoView(); } catch (ignored) {} }
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    var cx = Math.round(rect.left + rect.width / 2);
                    var cy = Math.round(rect.top + rect.height / 2);
                    var tag = el.tagName ? el.tagName.toLowerCase() : '';
                    var text = __waElementText(el).substring(0, 120);
                    var href = (el.getAttribute && el.getAttribute('href')) ? String(el.getAttribute('href')) : '';
                    var isFile = (tag === 'input' && String(el.type || '').toLowerCase() === 'file');
                    if (DO_CLICK) {
                        try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                        try { el.click(); }
                        catch (err) {
                            var ev = document.createEvent ? document.createEvent('MouseEvents') : null;
                            if (ev) {
                                ev.initMouseEvent('click', true, true, window, 1, cx, cy, cx, cy, false, false, false, false, 0, null);
                                el.dispatchEvent(ev);
                            }
                        }
                    }
                    return JSON.stringify({
                        ok: true,
                        tag: tag,
                        text: text,
                        label: __waLabelFor(el),
                        href: href,
                        isPassword: __waIsPassword(el),
                        isFileInput: isFile,
                        rect: { x: cx, y: cy, w: Math.round(rect.width), h: Math.round(rect.height) }
                    });
                })();
                """;
    }

    static String typeScript(String target, String text, boolean clear, boolean submit) {
        String safeText = (text != null) ? text : "";
        return "(function () {\n"
                + HELPERS_JS
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var VALUE = " + toJsLiteral(safeText) + ";\n"
                + "var CLEAR = " + clear + ";\n"
                + "var SUBMIT = " + submit + ";\n"
                + """
                    var el = __waResolve(TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    if (el.disabled) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    try { el.scrollIntoView({ block: 'center', inline: 'center' }); }
                    catch (e) { try { el.scrollIntoView(); } catch (ignored) {} }
                    try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                    var tag = el.tagName ? el.tagName.toLowerCase() : '';
                    var existing = (tag === 'input' || tag === 'textarea')
                        ? String(el.value || '')
                        : String(el.textContent || '');
                    var next = CLEAR ? VALUE : (existing + VALUE);
                    if (!__waSetNativeValue(el, next)) {
                        return JSON.stringify({ ok: false, error: 'not_editable', tag: tag });
                    }
                    if (SUBMIT) {
                        var props = __waMakeKeyProps('Enter');
                        var prevented = false;
                        try {
                            prevented = !el.dispatchEvent(new KeyboardEvent('keydown', props));
                            el.dispatchEvent(new KeyboardEvent('keypress', props));
                            el.dispatchEvent(new KeyboardEvent('keyup', props));
                        } catch (ignored) {}
                        if (!prevented && el.form) {
                            try {
                                if (typeof el.form.requestSubmit === 'function') { el.form.requestSubmit(); }
                                else { el.form.submit(); }
                            } catch (ignored) {}
                        }
                    }
                    return JSON.stringify({
                        ok: true,
                        tag: tag,
                        isPassword: __waIsPassword(el),
                        label: __waLabelFor(el),
                        typedLength: VALUE.length
                    });
                })();
                """;
    }

    static String selectScript(String target, String valueOrLabel) {
        return "(function () {\n"
                + HELPERS_JS
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var WANTED = " + toJsLiteral((valueOrLabel != null) ? valueOrLabel : "") + ";\n"
                + """
                    var el = __waResolve(TARGET);
                    if (!el || !el.tagName || el.tagName.toUpperCase() !== 'SELECT') {
                        return JSON.stringify({ ok: false, error: el ? 'not_select' : 'not_found', target: TARGET });
                    }
                    if (el.disabled) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    var wLower = WANTED.trim().toLowerCase();
                    var matchedIdx = -1;
                    for (var i = 0; i < el.options.length; i++) {
                        var o = el.options[i];
                        if (String(o.value) === WANTED || __waTrim(o.text) === WANTED.trim()) {
                            matchedIdx = i;
                            break;
                        }
                    }
                    if (matchedIdx < 0) {
                        for (var j = 0; j < el.options.length; j++) {
                            var opt = el.options[j];
                            if (String(opt.value).toLowerCase() === wLower || __waTrim(opt.text).toLowerCase() === wLower) {
                                matchedIdx = j;
                                break;
                            }
                        }
                    }
                    if (matchedIdx < 0) {
                        return JSON.stringify({ ok: false, error: 'option_not_found', wanted: WANTED });
                    }
                    el.selectedIndex = matchedIdx;
                    try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (ignored) {}
                    try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (ignored) {}
                    var chosen = el.options[matchedIdx];
                    return JSON.stringify({
                        ok: true,
                        value: String(chosen.value),
                        text: __waTrim(chosen.text)
                    });
                })();
                """;
    }

    static String checkScript(String target, boolean checked) {
        return "(function () {\n"
                + HELPERS_JS
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var WANTED = " + checked + ";\n"
                + """
                    var el = __waResolve(TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    if (el.disabled) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    var t = (el.tagName && el.tagName.toUpperCase() === 'INPUT') ? String(el.type || '').toLowerCase() : '';
                    if (t !== 'checkbox' && t !== 'radio') {
                        return JSON.stringify({ ok: false, error: 'not_checkable', target: TARGET });
                    }
                    if (Boolean(el.checked) !== WANTED) {
                        var proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
                        var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'checked') : null;
                        if (desc && typeof desc.set === 'function') {
                            desc.set.call(el, WANTED);
                        } else {
                            el.checked = WANTED;
                        }
                        try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (ignored) {}
                        try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (ignored) {}
                    }
                    return JSON.stringify({ ok: true, checked: Boolean(el.checked) });
                })();
                """;
    }

    static String pressKeyScript(String key) {
        return "(function () {\n"
                + HELPERS_JS
                + "var KEY = " + toJsLiteral(key) + ";\n"
                + """
                    var target = document.activeElement || document.body || document.documentElement;
                    if (!target) {
                        return JSON.stringify({ ok: false, error: 'no_target' });
                    }
                    var props = __waMakeKeyProps(KEY);
                    var notCancelled = true;
                    try {
                        notCancelled = target.dispatchEvent(new KeyboardEvent('keydown', props));
                        target.dispatchEvent(new KeyboardEvent('keypress', props));
                        target.dispatchEvent(new KeyboardEvent('keyup', props));
                    } catch (ignored) {}
                    if (props.key === 'Enter' && notCancelled) {
                        if (target.form && (target.tagName === 'INPUT' || target.tagName === 'SELECT')) {
                            try {
                                if (typeof target.form.requestSubmit === 'function') { target.form.requestSubmit(); }
                                else { target.form.submit(); }
                            } catch (ignored) {}
                        } else if (target.tagName === 'A' || target.tagName === 'BUTTON' || (target.getAttribute && target.getAttribute('role') === 'button')) {
                            try { target.click(); } catch (ignored) {}
                        }
                    }
                    return JSON.stringify({ ok: true, key: props.key });
                })();
                """;
    }

    static String scrollScript(String direction, int amount, String target) {
        String dir = (direction != null) ? direction.trim().toLowerCase() : "down";
        return "(function () {\n"
                + HELPERS_JS
                + "var DIR = " + toJsLiteral(dir) + ";\n"
                + "var AMOUNT = " + amount + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    if (TARGET) {
                        var el = __waResolve(TARGET);
                        if (!el) {
                            return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                        }
                        try { el.scrollIntoView({ block: 'center', inline: 'center' }); }
                        catch (e) { try { el.scrollIntoView(); } catch (ignored) {} }
                    } else if (DIR === 'top') {
                        window.scrollTo(0, 0);
                    } else if (DIR === 'bottom') {
                        var maxH = (document.documentElement && document.documentElement.scrollHeight) || (document.body && document.body.scrollHeight) || 0;
                        window.scrollTo(0, maxH);
                    } else if (DIR === 'up') {
                        window.scrollBy(0, -AMOUNT);
                    } else if (DIR === 'left') {
                        window.scrollBy(-AMOUNT, 0);
                    } else if (DIR === 'right') {
                        window.scrollBy(AMOUNT, 0);
                    } else {
                        window.scrollBy(0, AMOUNT);
                    }
                    return JSON.stringify({
                        ok: true,
                        scrollX: Math.round(window.scrollX || window.pageXOffset || 0),
                        scrollY: Math.round(window.scrollY || window.pageYOffset || 0)
                    });
                })();
                """;
    }

    static String conditionScript(JsonObject cond) {
        return "(function () {\n"
                + HELPERS_JS
                + "var COND = " + toJsLiteral(cond) + ";\n"
                + """
                    var url = String(window.location ? window.location.href : '');
                    var ready = String(document && document.readyState ? document.readyState : '');
                    var matched = true;
                    if (COND.ready) {
                        if (COND.ready === 'complete' && ready !== 'complete') { matched = false; }
                        else if (COND.ready === 'interactive' && ready !== 'interactive' && ready !== 'complete') { matched = false; }
                    }
                    if (matched && COND.urlContains) {
                        if (url.indexOf(String(COND.urlContains)) < 0) { matched = false; }
                    }
                    if (matched && COND.urlRegex) {
                        try {
                            if (!new RegExp(String(COND.urlRegex)).test(url)) { matched = false; }
                        } catch (e) {
                            return JSON.stringify({ ok: false, matched: false, error: String(e) });
                        }
                    }
                    if (matched && COND.text) {
                        var bodyText = (document && document.body) ? String(document.body.innerText || document.body.textContent || '') : '';
                        if (bodyText.indexOf(String(COND.text)) < 0) { matched = false; }
                    }
                    if (matched && COND.target) {
                        var el = __waResolve(String(COND.target));
                        var wantState = COND.state ? String(COND.state).toLowerCase() : 'visible';
                        if (wantState === 'hidden' || wantState === 'detached') {
                            matched = !el || (wantState === 'hidden' && !__waIsVisible(el));
                        } else if (wantState === 'attached') {
                            matched = !!el;
                        } else {
                            matched = !!(el && __waIsVisible(el));
                        }
                    }
                    return JSON.stringify({ ok: true, matched: matched, url: url, readyState: ready });
                })();
                """;
    }

    static String extractScript(JsonElement schema) {
        return extractScript(schema, true);
    }

    static String extractScript(JsonElement schema, boolean redactPasswords) {
        return "(function () {\n"
                + HELPERS_JS
                + "var SCHEMA = " + toJsLiteral(schema) + ";\n"
                + "var REDACT = " + redactPasswords + ";\n"
                + """
                    function readSingle(el, cfg) {
                        if (!el) { return null; }
                        if (cfg && cfg.attr) {
                            var attrName = String(cfg.attr);
                            var attrVal = el.getAttribute ? el.getAttribute(attrName) : null;
                            if (REDACT && __waIsPassword(el) && attrName.toLowerCase() === 'value') {
                                return el.value ? '***' : (attrVal ? '***' : attrVal);
                            }
                            return attrVal;
                        }
                        if (cfg && cfg.html) {
                            if (!REDACT) {
                                return el.innerHTML;
                            }
                            if (__waIsPassword(el)) {
                                return '';
                            }
                            if (el.cloneNode && el.querySelectorAll) {
                                var maskSel = 'input, textarea, [autocomplete], [contenteditable]';
                                var origNodes = el.querySelectorAll(maskSel);
                                var clone = el.cloneNode(true);
                                var cloneNodes = clone.querySelectorAll(maskSel);
                                for (var pi = 0; pi < origNodes.length && pi < cloneNodes.length; pi++) {
                                    if (__waIsPassword(origNodes[pi])) {
                                        var cn = cloneNodes[pi];
                                        var cTag = cn.tagName ? cn.tagName.toUpperCase() : '';
                                        if (cTag === 'INPUT' || cTag === 'TEXTAREA') {
                                            cn.value = '';
                                            cn.setAttribute('value', '***');
                                        } else {
                                            cn.textContent = '***';
                                        }
                                    }
                                }
                                return clone.innerHTML;
                            }
                            return el.innerHTML;
                        }
                        var tag = el.tagName ? el.tagName.toUpperCase() : '';
                        if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') {
                            if (REDACT && __waIsPassword(el)) { return el.value ? '***' : ''; }
                            return el.value;
                        }
                        return __waTrim(el.innerText || el.textContent);
                    }
                    function readTable(tableSel, maxRows) {
                        var tbl = __waResolve(tableSel);
                        if (!tbl) { return []; }
                        var rows = tbl.querySelectorAll('tr');
                        var headers = [];
                        var startRow = 0;
                        if (rows.length > 0) {
                            var ths = rows[0].querySelectorAll('th');
                            if (ths.length > 0) {
                                for (var h = 0; h < ths.length; h++) {
                                    headers.push(__waTrim(ths[h].innerText || ths[h].textContent) || ('col' + h));
                                }
                                startRow = 1;
                            }
                        }
                        var out = [];
                        var limit = maxRows > 0 ? maxRows : 200;
                        for (var r = startRow; r < rows.length && out.length < limit; r++) {
                            var cells = rows[r].querySelectorAll('td, th');
                            if (cells.length === 0) { continue; }
                            var rowObj = Object.create(null);
                            for (var c = 0; c < cells.length; c++) {
                                var key = (c < headers.length && headers[c]) ? headers[c] : ('col' + c);
                                rowObj[key] = __waTrim(cells[c].innerText || cells[c].textContent);
                            }
                            out.push(rowObj);
                        }
                        return out;
                    }
                    function evalSpec(spec) {
                        if (typeof spec === 'string') {
                            return readSingle(__waResolve(spec), null);
                        }
                        if (!spec || typeof spec !== 'object') {
                            return null;
                        }
                        if (spec.table) {
                            return readTable(String(spec.table), spec.maxRows || 200);
                        }
                        var sel = spec.selector ? String(spec.selector) : (spec.target ? String(spec.target) : '');
                        if (!sel) { return null; }
                        if (spec.all) {
                            var found = [];
                            if (sel.indexOf('text=') === 0) {
                                found = __waResolveAllByText(sel.substring(5));
                            } else if (sel.indexOf('xpath=') === 0 || /^e\\d+$/i.test(sel.trim())) {
                                var one = __waResolve(sel);
                                if (one) { found.push(one); }
                            } else {
                                __waQueryAllDeep(document, sel, found);
                            }
                            var lim = (spec.limit && spec.limit > 0) ? spec.limit : 200;
                            var list = [];
                            for (var i = 0; i < found.length && list.length < lim; i++) {
                                list.push(readSingle(found[i], spec));
                            }
                            return list;
                        }
                        return readSingle(__waResolve(sel), spec);
                    }
                    if (SCHEMA && typeof SCHEMA === 'object' && SCHEMA.fields && typeof SCHEMA.fields === 'object') {
                        var data = Object.create(null);
                        var keys = Object.keys(SCHEMA.fields);
                        for (var i = 0; i < keys.length; i++) {
                            var k = keys[i];
                            data[k] = evalSpec(SCHEMA.fields[k]);
                        }
                        return JSON.stringify({ ok: true, value: data });
                    }
                    return JSON.stringify({ ok: true, value: evalSpec(SCHEMA) });
                })();
                """;
    }

    static String evalScript(String userScript) {
        String source = (userScript != null) ? userScript : "";
        return "(function () {\n"
                + "var __src = " + toJsLiteral(source) + ";\n"
                + "try {\n"
                + "  var __fn;\n"
                + "  try {\n"
                + "    __fn = new Function('return (\\n' + __src + '\\n)');\n"
                + "  } catch (syntaxErr) {\n"
                + "    __fn = new Function(__src);\n"
                + "  }\n"
                + "  var __res = __fn.call(window);\n"
                + "  if (__res === undefined) { __res = null; }\n"
                + "  return JSON.stringify({ ok: true, value: __res });\n"
                + "} catch (e) {\n"
                + "  return JSON.stringify({ ok: false, error: (e && e.message) ? String(e.message) : String(e) });\n"
                + "}\n"
                + "})();\n";
    }

    static String resolveFileInputScript(String targetSelector) {
        return "(function () {\n"
                + HELPERS_JS
                + "var TARGET = " + toJsLiteral(targetSelector) + ";\n"
                + """
                    var el = __waResolve(TARGET);
                    if (!el) {
                        throw new Error('__WA_NOT_FOUND__');
                    }
                    if (!el.tagName || el.tagName.toUpperCase() !== 'INPUT'
                            || String(el.type || '').toLowerCase() !== 'file') {
                        throw new Error('__WA_NOT_FILE_INPUT__');
                    }
                    return el;
                })();
                """;
    }

    static String inspectTargetScript(String targetSelector) {
        return "(function () {\n"
                + HELPERS_JS
                + "var TARGET = " + toJsLiteral(targetSelector) + ";\n"
                + """
                    var el = __waResolve(TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false });
                    }
                    return JSON.stringify({
                        ok: true,
                        tag: el.tagName ? el.tagName.toLowerCase() : '',
                        text: __waElementText(el).substring(0, 120),
                        label: __waLabelFor(el),
                        href: (el.getAttribute && el.getAttribute('href')) ? String(el.getAttribute('href')) : '',
                        isPassword: __waIsPassword(el)
                    });
                })();
                """;
    }

    private static String toJsLiteral(Object value) {
        return JsonUtil.GSON.toJson(value)
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029");
    }
}
