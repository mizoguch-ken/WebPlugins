package ken.mizoguch.webviewer.webauto;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.List;

/**
 * Engine-agnostic ES5-compatible browser DOM scripts executed inside either JavaFX {@code WebView}
 * or Chromium CDP via {@code Runtime.evaluate}. Every script returns a serialized JSON string so
 * callers parse identical payloads across engines.
 */
final class WebAutoDomScript {

    private static final String CORE_HELPERS_JS = """
            function __waTrim(s) {
                return (s == null) ? '' : String(s).replace(/\\s+/g, ' ').trim();
            }
            function __waVisibleRect(win, el) {
                if (!el || !el.isConnected) { return null; }
                try {
                    var w = (el.ownerDocument && el.ownerDocument.defaultView) || win || window;
                    var style = (w && w.getComputedStyle) ? w.getComputedStyle(el) : null;
                    if (style) {
                        if (style.display === 'none' || style.visibility === 'hidden') { return null; }
                        if (parseFloat(style.opacity) === 0) { return null; }
                    }
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    if (rect && rect.width > 0 && rect.height > 0) { return rect; }
                    if (el.getClientRects && el.getClientRects().length > 0) {
                        return rect || { left: 0, top: 0, width: 0, height: 0 };
                    }
                    return null;
                } catch (e) {
                    return el.getBoundingClientRect ? el.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                }
            }
            function __waIsVisible(win, el) {
                return !!__waVisibleRect(win, el);
            }
            function __waIsDisabled(el) {
                if (!el) { return false; }
                if (el.disabled) { return true; }
                var aria = el.getAttribute ? __waTrim(el.getAttribute('aria-disabled')).toLowerCase() : '';
                return aria === 'true';
            }
            function __waIsContentEditable(el) {
                if (!el) { return false; }
                if (el.isContentEditable) { return true; }
                if (el.getAttribute && el.hasAttribute && el.hasAttribute('contenteditable')) {
                    var ce = String(el.getAttribute('contenteditable') || '').replace(/^\\s+|\\s+$/g, '').toLowerCase();
                    return ce === '' || ce === 'true' || ce === 'plaintext-only';
                }
                return false;
            }
            function __waFollowLabelControl(doc, el, selectorFilter) {
                if (!el || !el.tagName || el.tagName.toUpperCase() !== 'LABEL') { return el; }
                var d = el.ownerDocument || doc || document;
                if (el.control) { return el.control; }
                var forId = el.getAttribute ? __waTrim(el.getAttribute('for')) : '';
                if (forId && d && d.getElementById) {
                    var byId = d.getElementById(forId);
                    if (byId) { return byId; }
                }
                if (el.querySelectorAll) {
                    var filter = selectorFilter || 'input, select, textarea, [role="checkbox"], [role="switch"], [role="radio"], [role="combobox"], [role="listbox"], [contenteditable]';
                    var inner = el.querySelectorAll(filter);
                    if (inner && inner.length === 1) { return inner[0]; }
                }
                return el;
            }
            function __waComputeRole(el) {
                if (!el || !el.tagName) { return ''; }
                var explicitRole = el.getAttribute ? __waTrim(el.getAttribute('role')).toLowerCase() : '';
                if (explicitRole) {
                    var parts = explicitRole.split(/\\s+/);
                    if (parts.length > 0 && parts[0]) { return parts[0]; }
                }
                var tag = el.tagName.toUpperCase();
                if (tag === 'BUTTON') { return 'button'; }
                if (tag === 'A' && el.hasAttribute && el.hasAttribute('href')) { return 'link'; }
                if (tag === 'INPUT') {
                    var t = String(el.type || 'text').toLowerCase();
                    if (t === 'checkbox') { return 'checkbox'; }
                    if (t === 'radio') { return 'radio'; }
                    if (t === 'button' || t === 'submit' || t === 'reset' || t === 'image') { return 'button'; }
                    if (t === 'number') { return 'spinbutton'; }
                    if (t === 'range') { return 'slider'; }
                    if (el.hasAttribute && el.hasAttribute('list')) { return 'combobox'; }
                    if (t === 'hidden') { return ''; }
                    return 'textbox';
                }
                if (tag === 'TEXTAREA') { return 'textbox'; }
                if (tag === 'SELECT') {
                    return (el.multiple || (el.size && el.size > 1)) ? 'listbox' : 'combobox';
                }
                if (tag === 'OPTION') { return 'option'; }
                if (__waIsContentEditable(el)) { return 'textbox'; }
                return '';
            }
            function __waIsPassword(win, el) {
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
                    var w = (el.ownerDocument && el.ownerDocument.defaultView) || win || window;
                    var style = (w && w.getComputedStyle) ? w.getComputedStyle(el) : null;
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
                var all = (selector === '*') ? items : root.querySelectorAll('*');
                for (var j = 0; j < all.length; j++) {
                    if (all[j].shadowRoot) {
                        __waQueryAllDeep(all[j].shadowRoot, selector, out);
                    }
                }
            }
            function __waBuildLabelForMap(doc) {
                var d = doc || document;
                var map = Object.create(null);
                if (!d || !d.getElementsByTagName) { return map; }
                var labels = d.getElementsByTagName('label');
                for (var i = 0; i < labels.length; i++) {
                    var lbl = labels[i];
                    var f = lbl.getAttribute ? lbl.getAttribute('for') : '';
                    if (f && !map[f]) {
                        var txt = __waTrim(lbl.innerText || lbl.textContent);
                        if (txt) { map[f] = txt; }
                    }
                }
                return map;
            }
            function __waLabelFor(doc, win, el, labelMap) {
                if (!el) { return ''; }
                var d = el.ownerDocument || doc || document;
                var w = (d && d.defaultView) || win || window;
                var aria = el.getAttribute ? __waTrim(el.getAttribute('aria-label')) : '';
                if (aria) { return aria; }
                var labelledBy = el.getAttribute ? __waTrim(el.getAttribute('aria-labelledby')) : '';
                if (labelledBy && d && d.getElementById) {
                    var ids = labelledBy.split(/\\s+/);
                    var parts = [];
                    for (var i = 0; i < ids.length; i++) {
                        var ref = d.getElementById(ids[i]);
                        if (ref) { parts.push(__waTrim(ref.innerText || ref.textContent)); }
                    }
                    var joined = __waTrim(parts.join(' '));
                    if (joined) { return joined; }
                }
                if (el.id) {
                    if (labelMap) {
                        var mapped = labelMap[el.id];
                        if (mapped) { return mapped; }
                    } else if (el.labels && el.labels.length > 0) {
                        for (var li = 0; li < el.labels.length; li++) {
                            var ltxt = __waTrim(el.labels[li].innerText || el.labels[li].textContent);
                            if (ltxt) { return ltxt; }
                        }
                    } else if (d && d.querySelector) {
                        try {
                            var escapedId = (w && w.CSS && typeof w.CSS.escape === 'function')
                                ? w.CSS.escape(el.id)
                                : el.id.replace(/[^A-Za-z0-9_-]/g, '');
                            if (escapedId) {
                                var lbl = d.querySelector('label[for="' + escapedId + '"]');
                                if (lbl) {
                                    var lt = __waTrim(lbl.innerText || lbl.textContent);
                                    if (lt) { return lt; }
                                }
                            }
                        } catch (ignored) {}
                    }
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
            function __waSplitNth(target) {
                var t = (target == null) ? '' : String(target).replace(/^\\s+|\\s+$/g, '');
                var m = /^(.*?)\\s*>>\\s*nth=(-?\\d+)\\s*$/i.exec(t);
                if (m) {
                    return { base: String(m[1] || '').replace(/^\\s+|\\s+$/g, ''), nth: parseInt(m[2], 10), hasNth: true };
                }
                return { base: t, nth: 0, hasNth: false };
            }
            function __waFilterByText(doc, win, candidates, needle, onlyInnermost, labelMap) {
                var exact = [];
                var partial = [];
                var d = doc || document;
                var lm = labelMap || __waBuildLabelForMap(d);
                for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    if (!__waIsVisible(win, c)) { continue; }
                    var hitExact = false;
                    var hitPartial = false;
                    var t0 = __waElementText(c).toLowerCase();
                    if (t0) {
                        if (t0 === needle) { hitExact = true; }
                        else if (t0.indexOf(needle) >= 0) { hitPartial = true; }
                    }
                    if (!hitExact) {
                        var t1 = __waLabelFor(d, win, c, lm).toLowerCase();
                        if (t1) {
                            if (t1 === needle) { hitExact = true; }
                            else if (t1.indexOf(needle) >= 0) { hitPartial = true; }
                        }
                    }
                    if (!hitExact && c.getAttribute) {
                        var t2 = __waTrim(c.getAttribute('placeholder')).toLowerCase();
                        if (t2) {
                            if (t2 === needle) { hitExact = true; }
                            else if (t2.indexOf(needle) >= 0) { hitPartial = true; }
                        }
                    }
                    if (hitExact) { exact.push(c); }
                    else if (hitPartial) { partial.push(c); }
                }
                var out = exact.length > 0 ? exact.concat(partial) : partial;
                if (!onlyInnermost || out.length <= 1) { return out; }
                var leaf = [];
                for (var a = 0; a < out.length; a++) {
                    var cand = out[a];
                    var containsOther = false;
                    for (var b = 0; b < out.length; b++) {
                        if (a !== b && cand.contains && cand.contains(out[b])) {
                            containsOther = true;
                            break;
                        }
                    }
                    if (!containsOther) { leaf.push(cand); }
                }
                return leaf.length > 0 ? leaf : out;
            }
            function __waResolveAllByText(doc, win, rawNeedle) {
                var needle = __waTrim(rawNeedle).toLowerCase();
                if (!needle) { return []; }
                var d = doc || document;
                var labelMap = __waBuildLabelForMap(d);
                var interactive = [];
                __waQueryAllDeep(d, 'button, a[href], input, select, textarea, [role="button"], [role="link"], [role="menuitem"], [role="tab"], [role="option"], [role="checkbox"], [role="switch"], [role="radio"], [role="combobox"], [role="listbox"], label, summary, [tabindex]', interactive);
                var found = __waFilterByText(d, win, interactive, needle, false, labelMap);
                if (found.length > 0) { return found; }
                var containers = [];
                __waQueryAllDeep(d, 'h1, h2, h3, h4, h5, h6, p, span, div, li, td, th, dt, dd, strong, em, small', containers);
                return __waFilterByText(d, win, containers, needle, true, labelMap);
            }
            function __waResolveAllByLabel(doc, win, rawNeedle) {
                var needle = __waTrim(rawNeedle).toLowerCase();
                if (!needle) { return []; }
                var d = doc || document;
                var w = win || (d && d.defaultView) || window;
                var labelMap = __waBuildLabelForMap(d);
                var candidates = [];
                __waQueryAllDeep(d, 'input:not([type="hidden"]), select, textarea, button, [contenteditable=""], [contenteditable="true"], [contenteditable="plaintext-only"], [role="textbox"], [role="combobox"], [role="listbox"], [role="checkbox"], [role="switch"], [role="radio"], [role="spinbutton"], [role="slider"]', candidates);
                var exact = [];
                var partial = [];
                for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    if (!__waIsVisible(w, c)) { continue; }
                    var lbl = __waLabelFor(d, w, c, labelMap).toLowerCase();
                    if (!lbl) { continue; }
                    if (lbl === needle) { exact.push(c); }
                    else if (lbl.indexOf(needle) >= 0) { partial.push(c); }
                }
                return exact.length > 0 ? exact.concat(partial) : partial;
            }
            function __waResolveAllByPlaceholder(doc, win, rawNeedle) {
                var needle = __waTrim(rawNeedle).toLowerCase();
                if (!needle) { return []; }
                var d = doc || document;
                var w = win || (d && d.defaultView) || window;
                var candidates = [];
                __waQueryAllDeep(d, '[placeholder], [aria-placeholder]', candidates);
                var exact = [];
                var partial = [];
                for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    var p1 = c.getAttribute ? __waTrim(c.getAttribute('placeholder')).toLowerCase() : '';
                    var p2 = c.getAttribute ? __waTrim(c.getAttribute('aria-placeholder')).toLowerCase() : '';
                    var isEx = (p1 === needle || p2 === needle);
                    var isPa = !isEx && ((p1 && p1.indexOf(needle) >= 0) || (p2 && p2.indexOf(needle) >= 0));
                    if (!isEx && !isPa) { continue; }
                    if (!__waIsVisible(w, c)) { continue; }
                    if (isEx) { exact.push(c); }
                    else { partial.push(c); }
                }
                return exact.length > 0 ? exact.concat(partial) : partial;
            }
            function __waRoleCandidateSelector(doc, roleName) {
                if (roleName === 'button') { return 'button, input, [role]'; }
                if (roleName === 'link') { return 'a[href], [role]'; }
                if (roleName === 'checkbox' || roleName === 'radio' || roleName === 'spinbutton' || roleName === 'slider') {
                    return 'input, [role]';
                }
                if (roleName === 'combobox') { return 'select, input[list], [role]'; }
                if (roleName === 'listbox') { return 'select, [role]'; }
                if (roleName === 'option') { return 'option, [role]'; }
                if (roleName === 'textbox') {
                    return (doc && doc.designMode === 'on')
                        ? '*'
                        : 'input:not([type="hidden"]), textarea, [contenteditable], [contenteditable] *, [role]';
                }
                return '[role]';
            }
            function __waResolveAllByRole(doc, win, rawSpec) {
                var spec = String(rawSpec || '').replace(/^\\s+|\\s+$/g, '');
                if (!spec) { return []; }
                var roleName = spec;
                var nameNeedle = '';
                var hasName = false;
                var m = /^([A-Za-z0-9_-]+)\\s*\\[\\s*name\\s*=\\s*(?:"((?:\\\\.|[^"\\\\])*)"|'((?:\\\\.|[^'\\\\])*)'|([^\\]]*))\\s*\\]\\s*$/i.exec(spec);
                if (m) {
                    roleName = m[1];
                    var rawN = (typeof m[2] === 'string') ? m[2].replace(/\\\\(.)/g, '$1')
                        : ((typeof m[3] === 'string') ? m[3].replace(/\\\\(.)/g, '$1') : (m[4] || ''));
                    nameNeedle = __waTrim(rawN).toLowerCase();
                    hasName = true;
                } else {
                    roleName = __waTrim(spec);
                }
                roleName = roleName.toLowerCase();
                if (!roleName) { return []; }
                var d = doc || document;
                var w = win || (d && d.defaultView) || window;
                var all = [];
                __waQueryAllDeep(d, __waRoleCandidateSelector(d, roleName), all);
                var labelMap = hasName ? __waBuildLabelForMap(d) : null;
                var exact = [];
                var partial = [];
                for (var i = 0; i < all.length; i++) {
                    var el = all[i];
                    if (__waComputeRole(el) !== roleName) { continue; }
                    if (!__waIsVisible(w, el)) { continue; }
                    if (!hasName) {
                        exact.push(el);
                        continue;
                    }
                    var hitExact = false;
                    var hitPartial = false;
                    var lText = __waLabelFor(d, w, el, labelMap).toLowerCase();
                    if (lText) {
                        if (lText === nameNeedle) { hitExact = true; }
                        else if (lText.indexOf(nameNeedle) >= 0) { hitPartial = true; }
                    }
                    if (!hitExact) {
                        var eText = __waElementText(el).toLowerCase();
                        if (eText) {
                            if (eText === nameNeedle) { hitExact = true; }
                            else if (eText.indexOf(nameNeedle) >= 0) { hitPartial = true; }
                        }
                    }
                    if (hitExact) { exact.push(el); }
                    else if (hitPartial) { partial.push(el); }
                }
                return exact.length > 0 ? exact.concat(partial) : partial;
            }
            function __waResolveRef(doc, win, refToken) {
                var key = refToken.toLowerCase();
                if (key.charAt(0) === '@') { key = key.substring(1); }
                var w = win || window;
                var store = w.__webauto_refs;
                var el = (store && store.map) ? store.map[key] : null;
                if (el && el.isConnected && (!doc || el.ownerDocument === doc)) { return el; }
                if (w !== window && window.__webauto_refs && window.__webauto_refs.map) {
                    el = window.__webauto_refs.map[key];
                    if (el && el.isConnected && (!doc || el.ownerDocument === doc)) { return el; }
                }
                return null;
            }
            function __waResolveAllInDoc(doc, win, target) {
                var d = doc || document;
                var w = win || (d && d.defaultView) || window;
                if (!target || typeof target !== 'string') { return []; }
                var parsed = __waSplitNth(target);
                var t = parsed.base;
                if (!t) { return []; }
                var all = [];
                if (/^@?e\\d+$/i.test(t)) {
                    var refEl = __waResolveRef(d, w, t);
                    if (refEl) { all.push(refEl); }
                } else if (t.indexOf('xpath=') === 0) {
                    var expr = t.substring(6);
                    var xr = (typeof XPathResult !== 'undefined') ? XPathResult.ORDERED_NODE_SNAPSHOT_TYPE : 7;
                    var snap = d.evaluate(expr, d, null, xr, null);
                    if (snap) {
                        for (var xi = 0; xi < snap.snapshotLength; xi++) {
                            var node = snap.snapshotItem(xi);
                            if (node) { all.push(node); }
                        }
                    }
                } else if (t.indexOf('text=') === 0) {
                    all = __waResolveAllByText(d, w, t.substring(5));
                } else if (t.indexOf('label=') === 0) {
                    all = __waResolveAllByLabel(d, w, t.substring(6));
                } else if (t.indexOf('placeholder=') === 0) {
                    all = __waResolveAllByPlaceholder(d, w, t.substring(12));
                } else if (t.indexOf('role=') === 0) {
                    all = __waResolveAllByRole(d, w, t.substring(5));
                } else {
                    __waQueryAllDeep(d, t, all);
                }
                if (parsed.hasNth) {
                    var idx = (parsed.nth < 0) ? (all.length + parsed.nth) : parsed.nth;
                    return (idx >= 0 && idx < all.length) ? [all[idx]] : [];
                }
                return all;
            }
            function __waResolveInDoc(doc, win, target) {
                var d = doc || document;
                var w = win || (d && d.defaultView) || window;
                if (!target || typeof target !== 'string') { return null; }
                var parsed = __waSplitNth(target);
                var t = parsed.base;
                if (!t) { return null; }
                if (!parsed.hasNth || parsed.nth === 0) {
                    if (/^@?e\\d+$/i.test(t)) {
                        return __waResolveRef(d, w, t);
                    }
                    if (t.indexOf('xpath=') === 0) {
                        var expr = t.substring(6);
                        var xrf = (typeof XPathResult !== 'undefined') ? XPathResult.FIRST_ORDERED_NODE_TYPE : 9;
                        var singleSnap = d.evaluate(expr, d, null, xrf, null);
                        return singleSnap ? singleSnap.singleNodeValue : null;
                    }
                    if (t.indexOf('text=') !== 0 && t.indexOf('label=') !== 0
                            && t.indexOf('placeholder=') !== 0 && t.indexOf('role=') !== 0) {
                        return __waQuerySelectorShadow(d, t);
                    }
                }
                var list = __waResolveAllInDoc(d, w, target);
                return list.length > 0 ? list[0] : null;
            }
            function __waResolveContext(framePath) {
                var doc = document;
                var win = window;
                var frameEls = [];
                if (framePath && framePath.length) {
                    for (var i = 0; i < framePath.length; i++) {
                        var rawSel = String(framePath[i] || '').replace(/^\\s+|\\s+$/g, '');
                        if (!rawSel) { continue; }
                        var frameEl = null;
                        if (/^\\d+$/.test(rawSel)) {
                            var frames = doc.querySelectorAll ? doc.querySelectorAll('iframe, frame') : [];
                            var idx = parseInt(rawSel, 10);
                            frameEl = (idx >= 0 && idx < frames.length) ? frames[idx] : null;
                        } else if (rawSel.indexOf('name=') === 0) {
                            var wantedName = rawSel.substring(5);
                            var named = doc.querySelectorAll ? doc.querySelectorAll('iframe, frame') : [];
                            for (var nf = 0; nf < named.length; nf++) {
                                if (named[nf].getAttribute && named[nf].getAttribute('name') === wantedName) {
                                    frameEl = named[nf];
                                    break;
                                }
                            }
                        } else {
                            try {
                                frameEl = __waResolveInDoc(doc, win, rawSel);
                            } catch (selErr) {
                                frameEl = null;
                            }
                        }
                        var fTag = (frameEl && frameEl.tagName) ? frameEl.tagName.toUpperCase() : '';
                        if (!frameEl || (fTag !== 'IFRAME' && fTag !== 'FRAME')) {
                            return { error: 'frame_not_found', frame: rawSel };
                        }
                        var nextDoc = null;
                        var nextWin = null;
                        try {
                            nextDoc = frameEl.contentDocument || (frameEl.contentWindow && frameEl.contentWindow.document);
                            nextWin = frameEl.contentWindow || (nextDoc && nextDoc.defaultView);
                        } catch (secErr) {
                            return { error: 'frame_cross_origin', frame: rawSel };
                        }
                        if (!nextDoc || !nextWin) {
                            return { error: 'frame_cross_origin', frame: rawSel };
                        }
                        frameEls.push(frameEl);
                        doc = nextDoc;
                        win = nextWin;
                    }
                }
                return { doc: doc, win: win, frameEls: frameEls };
            }
            """;

    private static final String SCROLL_OFFSET_JS = """
            function __waScrollIntoView(el) {
                if (!el || !el.scrollIntoView) { return; }
                try { el.scrollIntoView({ block: 'center', inline: 'center' }); }
                catch (e) { try { el.scrollIntoView(); } catch (ignored) {} }
            }
            function __waScrollContextAndElement(ctx, el) {
                if (ctx && ctx.frameEls) {
                    for (var i = 0; i < ctx.frameEls.length; i++) {
                        __waScrollIntoView(ctx.frameEls[i]);
                    }
                }
                __waScrollIntoView(el);
            }
            function __waContextOffset(ctx) {
                var ox = 0;
                var oy = 0;
                if (ctx && ctx.frameEls) {
                    for (var i = 0; i < ctx.frameEls.length; i++) {
                        var fe = ctx.frameEls[i];
                        var fr = fe.getBoundingClientRect ? fe.getBoundingClientRect() : null;
                        if (fr) {
                            ox += fr.left;
                            oy += fr.top;
                        }
                        try {
                            var fWin = (fe.ownerDocument && fe.ownerDocument.defaultView) || window;
                            var cs = (fWin && fWin.getComputedStyle) ? fWin.getComputedStyle(fe) : null;
                            if (cs) {
                                ox += (parseFloat(cs.borderLeftWidth) || 0) + (parseFloat(cs.paddingLeft) || 0);
                                oy += (parseFloat(cs.borderTopWidth) || 0) + (parseFloat(cs.paddingTop) || 0);
                            }
                        } catch (ignored) {}
                    }
                }
                return { x: ox, y: oy };
            }
            """;

    private static final String NATIVE_VALUE_JS = """
            function __waSetNativeValue(win, el, nextValue) {
                var w = (el.ownerDocument && el.ownerDocument.defaultView) || win || window;
                var tag = el.tagName ? el.tagName.toUpperCase() : '';
                if (tag === 'INPUT' || tag === 'TEXTAREA') {
                    var proto = (tag === 'INPUT')
                        ? (w.HTMLInputElement && w.HTMLInputElement.prototype)
                        : (w.HTMLTextAreaElement && w.HTMLTextAreaElement.prototype);
                    var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
                    if (desc && typeof desc.set === 'function') {
                        desc.set.call(el, nextValue);
                    } else {
                        el.value = nextValue;
                    }
                    try { el.dispatchEvent(new w.Event('input', { bubbles: true })); } catch (ignored) {}
                    try { el.dispatchEvent(new w.Event('change', { bubbles: true })); } catch (ignored) {}
                    return true;
                }
                if (__waIsContentEditable(el)) {
                    el.textContent = nextValue;
                    try { el.dispatchEvent(new w.Event('input', { bubbles: true })); } catch (ignored) {}
                    return true;
                }
                return false;
            }
            """;

    private static final String CHECKABLE_JS = """
            function __waReadChecked(doc, el) {
                var ctrl = __waFollowLabelControl(doc, el, null);
                if (!ctrl) { return false; }
                var tag = ctrl.tagName ? ctrl.tagName.toUpperCase() : '';
                if (tag === 'INPUT') {
                    var t = String(ctrl.type || '').toLowerCase();
                    if (t === 'checkbox' || t === 'radio') {
                        return Boolean(ctrl.checked);
                    }
                }
                if (ctrl.hasAttribute) {
                    if (ctrl.hasAttribute('aria-checked')) {
                        return __waTrim(ctrl.getAttribute('aria-checked')).toLowerCase() === 'true';
                    }
                    if (ctrl.hasAttribute('data-state')) {
                        var ds = __waTrim(ctrl.getAttribute('data-state')).toLowerCase();
                        if (ds === 'checked' || ds === 'on') { return true; }
                        if (ds === 'unchecked' || ds === 'off') { return false; }
                    }
                    if (ctrl.hasAttribute('aria-pressed')) {
                        return __waTrim(ctrl.getAttribute('aria-pressed')).toLowerCase() === 'true';
                    }
                }
                return false;
            }
            function __waFindCheckable(doc, el) {
                var ctrl = __waFollowLabelControl(doc, el, null);
                if (!ctrl || !ctrl.tagName) { return null; }
                var tag = ctrl.tagName.toUpperCase();
                if (tag === 'INPUT') {
                    var t = String(ctrl.type || '').toLowerCase();
                    if (t === 'checkbox' || t === 'radio') {
                        return { kind: 'native', role: t, el: ctrl };
                    }
                }
                var role = ctrl.getAttribute ? __waTrim(ctrl.getAttribute('role')).toLowerCase() : '';
                if (role) { role = role.split(/\\s+/)[0]; }
                if (role === 'checkbox' || role === 'switch' || role === 'radio') {
                    return { kind: 'aria', role: role, el: ctrl };
                }
                if (tag !== 'FORM' && tag !== 'BODY' && tag !== 'HTML' && tag !== 'TABLE'
                        && tag !== 'UL' && tag !== 'OL' && tag !== 'SECTION' && tag !== 'MAIN'
                        && ctrl.querySelectorAll) {
                    var inner = ctrl.querySelectorAll('input[type="checkbox"], input[type="radio"], [role="checkbox"], [role="switch"], [role="radio"]');
                    if (inner && inner.length === 1) {
                        var innerEl = inner[0];
                        var iTag = innerEl.tagName ? innerEl.tagName.toUpperCase() : '';
                        if (iTag === 'INPUT') {
                            return { kind: 'native', role: String(innerEl.type || '').toLowerCase(), el: innerEl };
                        }
                        var iRole = innerEl.getAttribute ? __waTrim(innerEl.getAttribute('role')).toLowerCase().split(/\\s+/)[0] : '';
                        if (iRole === 'checkbox' || iRole === 'switch' || iRole === 'radio') {
                            return { kind: 'aria', role: iRole, el: innerEl };
                        }
                    }
                }
                return null;
            }
            """;

    private static final String CONTROL_VALUE_JS = """
            function __waReadControlValue(win, el, redact) {
                if (!el) { return ''; }
                var tag = el.tagName ? el.tagName.toUpperCase() : '';
                if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') {
                    if (redact && __waIsPassword(win, el)) {
                        return el.value ? '***' : '';
                    }
                    return String(el.value || '');
                }
                var role = __waComputeRole(el);
                if (role === 'slider' || role === 'spinbutton') {
                    var vt = el.getAttribute ? __waTrim(el.getAttribute('aria-valuetext')) : '';
                    if (vt) { return vt; }
                    var vn = el.getAttribute ? __waTrim(el.getAttribute('aria-valuenow')) : '';
                    if (vn) { return vn; }
                    return __waElementText(el);
                }
                if (role === 'listbox') {
                    var selOpts = el.querySelectorAll ? el.querySelectorAll('[role="option"][aria-selected="true"]') : [];
                    if (selOpts && selOpts.length > 0) {
                        var vals = [];
                        for (var i = 0; i < selOpts.length; i++) {
                            if (__waIsVisible(win, selOpts[i])) {
                                var txt = __waElementText(selOpts[i]) || (selOpts[i].getAttribute ? __waTrim(selOpts[i].getAttribute('data-value')) : '');
                                if (txt) { vals.push(txt); }
                            }
                        }
                        if (vals.length > 0) { return vals.join(', '); }
                    }
                    return __waElementText(el);
                }
                if (role === 'combobox') {
                    var cvt = el.getAttribute ? __waTrim(el.getAttribute('aria-valuetext')) : '';
                    if (cvt) { return cvt; }
                    return __waElementText(el);
                }
                return __waElementText(el);
            }
            """;

    private static final String TRIGGER_CLICK_JS = """
            function __waTriggerClick(doc, win, el, skipScroll) {
                if (!el) { return; }
                var d = el.ownerDocument || doc || document;
                var w = (d && d.defaultView) || win || window;
                if (!skipScroll) { __waScrollIntoView(el); }
                var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                var cx = Math.round(rect.left + (rect.width / 2));
                var cy = Math.round(rect.top + (rect.height / 2));
                try {
                    if (typeof w.PointerEvent === 'function') {
                        el.dispatchEvent(new w.PointerEvent('pointerdown', {
                            bubbles: true, cancelable: true, view: w, button: 0, buttons: 1,
                            clientX: cx, clientY: cy, detail: 1, pointerId: 1, isPrimary: true
                        }));
                    }
                } catch (ignored) {}
                try {
                    el.dispatchEvent(new w.MouseEvent('mousedown', {
                        bubbles: true, cancelable: true, view: w, button: 0, buttons: 1,
                        clientX: cx, clientY: cy, detail: 1
                    }));
                } catch (ignored) {}
                try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                try {
                    if (typeof w.PointerEvent === 'function') {
                        el.dispatchEvent(new w.PointerEvent('pointerup', {
                            bubbles: true, cancelable: true, view: w, button: 0, buttons: 0,
                            clientX: cx, clientY: cy, detail: 1, pointerId: 1, isPrimary: true
                        }));
                    }
                } catch (ignored) {}
                try {
                    el.dispatchEvent(new w.MouseEvent('mouseup', {
                        bubbles: true, cancelable: true, view: w, button: 0, buttons: 0,
                        clientX: cx, clientY: cy, detail: 1
                    }));
                } catch (ignored) {}
                try {
                    el.dispatchEvent(new w.MouseEvent('click', {
                        bubbles: true, cancelable: true, view: w, button: 0, buttons: 0,
                        clientX: cx, clientY: cy, detail: 1
                    }));
                } catch (err) {
                    try { if (typeof el.click === 'function') { el.click(); } } catch (ignored) {}
                }
            }
            """;

    private static final String CUSTOM_SELECT_JS = """
            function __waClassifyCustomSelect(doc, el, depth) {
                var d = doc || document;
                var ctrl = __waFollowLabelControl(d, el, 'select, input[list], [role="combobox"], [role="listbox"], [aria-haspopup]');
                if (!ctrl || !ctrl.tagName) { return null; }
                var tag = ctrl.tagName.toUpperCase();
                if (tag === 'SELECT') {
                    return { mode: 'native', el: ctrl };
                }
                if (tag === 'INPUT' && ctrl.getAttribute && ctrl.getAttribute('list')) {
                    var listId = __waTrim(ctrl.getAttribute('list'));
                    var listEl = ctrl.list || (listId && d.getElementById ? d.getElementById(listId) : null);
                    var dlOptions = listEl
                        ? ((listEl.options && listEl.options.length) ? listEl.options : (listEl.querySelectorAll ? listEl.querySelectorAll('option') : []))
                        : [];
                    if (listEl && dlOptions && dlOptions.length > 0) {
                        return { mode: 'datalist', el: ctrl, listEl: listEl };
                    }
                }
                var role = ctrl.getAttribute ? __waTrim(ctrl.getAttribute('role')).toLowerCase() : '';
                if (role) { role = role.split(/\\s+/)[0]; }
                if (role === 'listbox') {
                    return { mode: 'custom', kind: 'listbox', el: ctrl };
                }
                if (role === 'combobox') {
                    return { mode: 'custom', kind: 'combobox', el: ctrl };
                }
                var hasPopup = ctrl.getAttribute ? __waTrim(ctrl.getAttribute('aria-haspopup')).toLowerCase() : '';
                if (hasPopup === 'listbox' || hasPopup === 'menu' || hasPopup === 'tree' || hasPopup === 'true') {
                    return { mode: 'custom', kind: 'combobox', el: ctrl };
                }
                if ((!depth || depth < 1) && tag !== 'FORM' && tag !== 'BODY' && tag !== 'HTML'
                        && tag !== 'INPUT' && tag !== 'TEXTAREA' && tag !== 'BUTTON' && tag !== 'A' && tag !== 'TABLE'
                        && ctrl.querySelectorAll) {
                    var inner = ctrl.querySelectorAll('select, [role="combobox"], [role="listbox"], [aria-haspopup="listbox"]');
                    if (inner && inner.length === 1) {
                        return __waClassifyCustomSelect(d, inner[0], (depth || 0) + 1);
                    }
                }
                return null;
            }
            function __waCollectCustomOptions(doc, win, el, strictScope) {
                var d = (el && el.ownerDocument) || doc || document;
                var w = (d && d.defaultView) || win || window;
                var optSel = '[role="option"], [role="menuitemradio"], [role="menuitemcheckbox"], [role="menuitem"]';
                var out = [];
                var seen = (typeof Set === 'function') ? new Set() : null;
                function pushOpt(node) {
                    if (!node || !__waIsVisible(w, node)) { return; }
                    if (seen) {
                        if (seen.has(node)) { return; }
                        seen.add(node);
                    } else {
                        if (out.indexOf(node) >= 0) { return; }
                    }
                    out.push(node);
                }
                function collectFromRoot(root) {
                    if (!root || !root.querySelectorAll) { return; }
                    var items = [];
                    __waQueryAllDeep(root, optSel, items);
                    for (var i = 0; i < items.length; i++) { pushOpt(items[i]); }
                }
                function collectByIdAttr(owner) {
                    if (!owner || !owner.getAttribute || !d || !d.getElementById) { return false; }
                    var idsStr = __waTrim(owner.getAttribute('aria-controls') || '') + ' ' + __waTrim(owner.getAttribute('aria-owns') || '');
                    var ids = __waTrim(idsStr).split(/\\s+/);
                    for (var i = 0; i < ids.length; i++) {
                        if (!ids[i]) { continue; }
                        var targetBox = d.getElementById(ids[i]);
                        if (targetBox) { collectFromRoot(targetBox); }
                    }
                    return out.length > 0;
                }
                if (el) {
                    if (collectByIdAttr(el)) { return out; }
                    if (el.closest) {
                        var ancCtrl = el.closest('[aria-controls], [aria-owns]');
                        if (ancCtrl && ancCtrl !== el && collectByIdAttr(ancCtrl)) { return out; }
                    }
                    if (el.querySelector) {
                        var childCtrl = el.querySelector('[aria-controls], [aria-owns]');
                        if (childCtrl && collectByIdAttr(childCtrl)) { return out; }
                    }
                }
                var elRole = el && el.getAttribute ? __waTrim(el.getAttribute('role')).toLowerCase().split(/\\s+/)[0] : '';
                if (el && (__waComputeRole(el) === 'listbox' || elRole === 'menu')) {
                    collectFromRoot(el);
                    if (out.length > 0) { return out; }
                }
                if (el) {
                    var boxSel = '[role="listbox"], [role="menu"]';
                    var innerBoxes = el.querySelectorAll ? el.querySelectorAll(boxSel) : [];
                    for (var ib = 0; ib < innerBoxes.length; ib++) {
                        if (__waIsVisible(w, innerBoxes[ib])) { collectFromRoot(innerBoxes[ib]); }
                    }
                    if (out.length > 0) { return out; }
                    if (el.parentNode && el.parentNode !== d.body && el.parentNode !== d.documentElement
                            && el.parentNode.querySelectorAll) {
                        var sibBoxes = el.parentNode.querySelectorAll(boxSel);
                        for (var sb = 0; sb < sibBoxes.length; sb++) {
                            if (__waIsVisible(w, sibBoxes[sb])) { collectFromRoot(sibBoxes[sb]); }
                        }
                        if (out.length > 0) { return out; }
                    }
                }
                var elId = (el && el.id) ? String(el.id) : '';
                if (!elId && strictScope) { return out; }
                var docBoxes = [];
                __waQueryAllDeep(d, '[role="listbox"], [role="menu"]', docBoxes);
                if (elId) {
                    for (var lb = 0; lb < docBoxes.length; lb++) {
                        if (!__waIsVisible(w, docBoxes[lb])) { continue; }
                        var lby = docBoxes[lb].getAttribute ? __waTrim(docBoxes[lb].getAttribute('aria-labelledby')) : '';
                        if (lby && (' ' + lby + ' ').indexOf(' ' + elId + ' ') >= 0) {
                            collectFromRoot(docBoxes[lb]);
                        }
                    }
                    if (out.length > 0) { return out; }
                }
                if (strictScope) { return out; }
                for (var db = 0; db < docBoxes.length; db++) {
                    if (__waIsVisible(w, docBoxes[db])) { collectFromRoot(docBoxes[db]); }
                }
                if (out.length > 0) { return out; }
                collectFromRoot(d);
                return out;
            }
            function __waFindComboboxSearchInput(doc, win, el) {
                var d = (el && el.ownerDocument) || doc || document;
                var w = (d && d.defaultView) || win || window;
                function isTextInp(node) {
                    if (!node || !node.tagName || node.tagName.toUpperCase() !== 'INPUT') { return false; }
                    var t = String(node.type || 'text').toLowerCase();
                    return t !== 'checkbox' && t !== 'radio' && t !== 'button' && t !== 'submit'
                        && t !== 'reset' && t !== 'hidden' && t !== 'file' && t !== 'image'
                        && __waIsVisible(w, node);
                }
                if (isTextInp(el)) { return el; }
                if (el && el.querySelectorAll) {
                    var inner = el.querySelectorAll('input');
                    for (var i = 0; i < inner.length; i++) {
                        if (isTextInp(inner[i])) { return inner[i]; }
                    }
                }
                if (el && el.getAttribute && d && d.getElementById) {
                    var idsStr = __waTrim(el.getAttribute('aria-controls') || '') + ' ' + __waTrim(el.getAttribute('aria-owns') || '');
                    var ids = __waTrim(idsStr).split(/\\s+/);
                    for (var j = 0; j < ids.length; j++) {
                        if (!ids[j]) { continue; }
                        var box = d.getElementById(ids[j]);
                        if (!box || !__waIsVisible(w, box)) { continue; }
                        var bInps = box.querySelectorAll ? box.querySelectorAll('input') : [];
                        for (var bi = 0; bi < bInps.length; bi++) {
                            if (isTextInp(bInps[bi])) { return bInps[bi]; }
                        }
                        if (box.parentNode && box.parentNode !== d.body && box.parentNode !== d.documentElement && box.parentNode.querySelectorAll) {
                            var pInps = box.parentNode.querySelectorAll('input');
                            for (var pi = 0; pi < pInps.length; pi++) {
                                if (isTextInp(pInps[pi])) { return pInps[pi]; }
                            }
                        }
                    }
                }
                var listboxes = [];
                __waQueryAllDeep(d, '[role="listbox"]', listboxes);
                for (var lb = 0; lb < listboxes.length; lb++) {
                    var boxEl = listboxes[lb];
                    if (!__waIsVisible(w, boxEl)) { continue; }
                    var parent = boxEl.parentNode;
                    if (parent && parent !== d.body && parent !== d.documentElement && parent.querySelectorAll) {
                        var lbInps = parent.querySelectorAll('input');
                        for (var li = 0; li < lbInps.length; li++) {
                            if (isTextInp(lbInps[li])) { return lbInps[li]; }
                        }
                    }
                }
                return null;
            }
            function __waMatchCustomOption(options, wantedItem) {
                if (!options || options.length === 0) { return null; }
                if (typeof wantedItem === 'number') {
                    return (wantedItem >= 0 && wantedItem < options.length) ? options[wantedItem] : null;
                }
                var s = (wantedItem == null) ? '' : String(wantedItem);
                var sTrim = __waTrim(s);
                if (/^index=(\\d+)$/i.test(sTrim)) {
                    var idx = parseInt(sTrim.substring(6), 10);
                    return (idx >= 0 && idx < options.length) ? options[idx] : null;
                }
                var sLow = sTrim.toLowerCase();
                var ciMatch = null;
                for (var i = 0; i < options.length; i++) {
                    var o = options[i];
                    var dv = o.getAttribute ? o.getAttribute('data-value') : null;
                    var va = o.getAttribute ? o.getAttribute('value') : null;
                    var txt = __waElementText(o);
                    var aria = o.getAttribute ? __waTrim(o.getAttribute('aria-label')) : '';
                    if ((dv != null && dv !== '' && String(dv) === s)
                            || (va != null && va !== '' && String(va) === s)
                            || (txt && txt === sTrim) || (aria && aria === sTrim)) {
                        return o;
                    }
                    if (!ciMatch && ((dv != null && dv !== '' && String(dv).toLowerCase() === sLow)
                            || (va != null && va !== '' && String(va).toLowerCase() === sLow)
                            || (txt && txt.toLowerCase() === sLow)
                            || (aria && aria.toLowerCase() === sLow))) {
                        ciMatch = o;
                    }
                }
                return ciMatch;
            }
            """;

    private static final String KEY_HELPERS_JS = """
            function __waParseKeySpec(rawKey, extraMods) {
                var raw = (rawKey == null) ? '' : String(rawKey);
                var trimmed = (raw === ' ') ? ' ' : raw.replace(/^\\s+|\\s+$/g, '');
                var ctrl = false, shift = false, alt = false, meta = false;
                if (extraMods && extraMods.length) {
                    for (var m = 0; m < extraMods.length; m++) {
                        var mn = String(extraMods[m] || '').toLowerCase();
                        if (mn === 'control' || mn === 'ctrl') { ctrl = true; }
                        else if (mn === 'shift') { shift = true; }
                        else if (mn === 'alt' || mn === 'option') { alt = true; }
                        else if (mn === 'meta' || mn === 'cmd' || mn === 'command') { meta = true; }
                    }
                }
                var cur = trimmed;
                while (true) {
                    var hit = /^(control|ctrl|shift|alt|option|meta|cmd|command)\\+(.+)$/i.exec(cur);
                    if (!hit) { break; }
                    var tok = hit[1].toLowerCase();
                    if (tok === 'control' || tok === 'ctrl') { ctrl = true; }
                    else if (tok === 'shift') { shift = true; }
                    else if (tok === 'alt' || tok === 'option') { alt = true; }
                    else if (tok === 'meta' || tok === 'cmd' || tok === 'command') { meta = true; }
                    cur = hit[2];
                }
                var k = (cur === ' ') ? ' ' : String(cur || '');
                var kl = k.toLowerCase();
                var code = k;
                var vk = 0;
                if (kl === 'enter' || kl === 'return') { k = 'Enter'; code = 'Enter'; vk = 13; }
                else if (kl === 'tab') { k = 'Tab'; code = 'Tab'; vk = 9; }
                else if (kl === 'escape' || kl === 'esc') { k = 'Escape'; code = 'Escape'; vk = 27; }
                else if (kl === 'backspace') { k = 'Backspace'; code = 'Backspace'; vk = 8; }
                else if (kl === 'delete' || kl === 'del') { k = 'Delete'; code = 'Delete'; vk = 46; }
                else if (kl === 'insert' || kl === 'ins') { k = 'Insert'; code = 'Insert'; vk = 45; }
                else if (kl === 'arrowdown' || kl === 'down') { k = 'ArrowDown'; code = 'ArrowDown'; vk = 40; }
                else if (kl === 'arrowup' || kl === 'up') { k = 'ArrowUp'; code = 'ArrowUp'; vk = 38; }
                else if (kl === 'arrowleft' || kl === 'left') { k = 'ArrowLeft'; code = 'ArrowLeft'; vk = 37; }
                else if (kl === 'arrowright' || kl === 'right') { k = 'ArrowRight'; code = 'ArrowRight'; vk = 39; }
                else if (kl === 'home') { k = 'Home'; code = 'Home'; vk = 36; }
                else if (kl === 'end') { k = 'End'; code = 'End'; vk = 35; }
                else if (kl === 'pageup') { k = 'PageUp'; code = 'PageUp'; vk = 33; }
                else if (kl === 'pagedown') { k = 'PageDown'; code = 'PageDown'; vk = 34; }
                else if (k === ' ' || kl === 'space') { k = ' '; code = 'Space'; vk = 32; }
                else if (/^f(\\d{1,2})$/i.test(kl)) {
                    var fn = parseInt(kl.substring(1), 10);
                    if (fn >= 1 && fn <= 12) {
                        k = 'F' + fn;
                        code = k;
                        vk = 111 + fn;
                    }
                } else if (k.length === 1) {
                    var chUp = k.toUpperCase();
                    if (chUp >= 'A' && chUp <= 'Z') { code = 'Key' + chUp; vk = chUp.charCodeAt(0); }
                    else if (k >= '0' && k <= '9') { code = 'Digit' + k; vk = k.charCodeAt(0); }
                    else { vk = chUp.charCodeAt(0); }
                }
                return {
                    key: k, code: code, keyCode: vk, which: vk,
                    ctrlKey: ctrl, shiftKey: shift, altKey: alt, metaKey: meta,
                    bubbles: true, cancelable: true
                };
            }
            function __waMakeKeyProps(key) {
                return __waParseKeySpec(key, null);
            }
            """;

    private WebAutoDomScript() {
    }

    private static List<String> safeFramePath(List<String> framePath) {
        return (framePath != null) ? framePath : List.of();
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

    static String framesScript(List<String> framePath) {
        List<String> safeFp = safeFramePath(framePath);
        if (safeFp.isEmpty()) {
            return """
                    (function () {
                        function trimTxt(s) { return (s == null) ? '' : String(s).replace(/\\s+/g, ' ').trim(); }
                        var list = document.querySelectorAll ? document.querySelectorAll('iframe, frame') : [];
                        var frames = [];
                        for (var i = 0; i < list.length; i++) {
                            var fe = list[i];
                            var id = fe.id ? String(fe.id) : '';
                            var name = fe.getAttribute ? trimTxt(fe.getAttribute('name')) : '';
                            var src = fe.getAttribute ? String(fe.getAttribute('src') || '') : '';
                            var titleAttr = fe.getAttribute ? trimTxt(fe.getAttribute('title')) : '';
                            var sameOrigin = false;
                            var fUrl = '';
                            var fTitle = '';
                            try {
                                var fd = fe.contentDocument || (fe.contentWindow && fe.contentWindow.document);
                                if (fd) {
                                    sameOrigin = true;
                                    fUrl = String((fd.location && fd.location.href) || '');
                                    fTitle = String(fd.title || '');
                                }
                            } catch (ignored) {}
                            var sel = id ? ('#' + id) : (name ? ('name=' + name) : String(i));
                            frames.push({
                                index: i,
                                id: id,
                                name: name,
                                src: src.substring(0, 300),
                                titleAttr: titleAttr,
                                selector: sel,
                                sameOrigin: sameOrigin,
                                url: fUrl,
                                title: fTitle
                            });
                        }
                        return JSON.stringify({ ok: true, depth: 0, frames: frames });
                    })();
                    """;
        }
        return "(function () {\n"
                + CORE_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFp) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var list = d.querySelectorAll ? d.querySelectorAll('iframe, frame') : [];
                    var frames = [];
                    for (var i = 0; i < list.length; i++) {
                        var fe = list[i];
                        var id = fe.id ? String(fe.id) : '';
                        var name = fe.getAttribute ? __waTrim(fe.getAttribute('name')) : '';
                        var src = fe.getAttribute ? String(fe.getAttribute('src') || '') : '';
                        var titleAttr = fe.getAttribute ? __waTrim(fe.getAttribute('title')) : '';
                        var sameOrigin = false;
                        var fUrl = '';
                        var fTitle = '';
                        try {
                            var fd = fe.contentDocument || (fe.contentWindow && fe.contentWindow.document);
                            if (fd) {
                                sameOrigin = true;
                                fUrl = String((fd.location && fd.location.href) || '');
                                fTitle = String(fd.title || '');
                            }
                        } catch (ignored) {}
                        var sel = id ? ('#' + id) : (name ? ('name=' + name) : String(i));
                        frames.push({
                            index: i,
                            id: id,
                            name: name,
                            src: src.substring(0, 300),
                            titleAttr: titleAttr,
                            selector: sel,
                            sameOrigin: sameOrigin,
                            url: fUrl,
                            title: fTitle
                        });
                    }
                    return JSON.stringify({ ok: true, depth: FRAME_PATH.length, frames: frames });
                })();
                """;
    }

    static String verifyFrameScript(List<String> framePath) {
        List<String> safeFp = safeFramePath(framePath);
        if (safeFp.isEmpty()) {
            return """
                    (function () {
                        return JSON.stringify({
                            ok: true,
                            depth: 0,
                            url: String(window.location ? window.location.href : ''),
                            title: String((document && document.title) ? document.title : '')
                        });
                    })();
                    """;
        }
        return "(function () {\n"
                + CORE_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFp) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    return JSON.stringify({
                        ok: true,
                        depth: FRAME_PATH.length,
                        url: String((ctx.win && ctx.win.location) ? ctx.win.location.href : ''),
                        title: String((ctx.doc && ctx.doc.title) ? ctx.doc.title : '')
                    });
                })();
                """;
    }

    static String snapshotScript(List<String> framePath, int maxElements, int maxTextChars, boolean redactPasswords) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + CHECKABLE_JS
                + CONTROL_VALUE_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var MAX_EL = " + maxElements + ";\n"
                + "var MAX_TXT = " + maxTextChars + ";\n"
                + "var REDACT = " + redactPasswords + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var off = __waContextOffset(ctx);
                    var labelMap = __waBuildLabelForMap(d);
                    var selector = 'a[href], button, input:not([type="hidden"]), select, textarea, summary, [role="button"], [role="link"], [role="textbox"], [role="checkbox"], [role="switch"], [role="radio"], [role="combobox"], [role="listbox"], [role="option"], [role="spinbutton"], [role="slider"], [role="tab"], [role="menuitem"], [contenteditable=""], [contenteditable="true"], [contenteditable="plaintext-only"], [tabindex]';
                    var raw = [];
                    __waQueryAllDeep(d, selector, raw);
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
                        var rect = __waVisibleRect(w, el);
                        if (!rect) { continue; }
                        var ref = 'e' + (nextRef++);
                        map[ref] = el;
                        var entry = {
                            ref: ref,
                            tag: el.tagName ? el.tagName.toLowerCase() : '',
                            rect: {
                                x: Math.round(rect.left + off.x + (rect.width / 2)),
                                y: Math.round(rect.top + off.y + (rect.height / 2)),
                                w: Math.round(rect.width),
                                h: Math.round(rect.height)
                            }
                        };
                        var role = el.getAttribute ? __waTrim(el.getAttribute('role')) : '';
                        if (role) { entry.role = role; }
                        var effRole = __waComputeRole(el);
                        var tagUp = el.tagName ? el.tagName.toUpperCase() : '';
                        if (tagUp === 'INPUT') {
                            entry.type = String(el.type || 'text').toLowerCase();
                        }
                        if (el.id) { entry.id = String(el.id); }
                        var nameAttr = el.getAttribute ? __waTrim(el.getAttribute('name')) : '';
                        if (nameAttr) { entry.name = nameAttr; }
                        var lbl = __waLabelFor(d, w, el, labelMap);
                        if (lbl) { entry.label = lbl.substring(0, 120); }
                        var text = (tagUp !== 'SELECT') ? __waElementText(el) : '';
                        if (text) { entry.text = text.substring(0, 120); }
                        var ph = el.getAttribute ? __waTrim(el.getAttribute('placeholder')) : '';
                        if (ph) { entry.placeholder = ph.substring(0, 80); }
                        if (tagUp === 'INPUT' || tagUp === 'TEXTAREA' || tagUp === 'SELECT') {
                            var inputType = tagUp === 'INPUT' ? String(el.type || 'text').toLowerCase() : '';
                            if (inputType === 'checkbox' || inputType === 'radio') {
                                entry.checked = !!el.checked;
                            } else if (tagUp === 'SELECT' && el.options && el.selectedIndex >= 0) {
                                var opt = el.options[el.selectedIndex];
                                entry.value = opt ? __waTrim(opt.text || opt.value) : String(el.value || '');
                            } else if (REDACT && __waIsPassword(w, el)) {
                                entry.value = el.value ? '***' : '';
                            } else if (el.value) {
                                entry.value = String(el.value).substring(0, 160);
                            }
                        } else if (effRole === 'checkbox' || effRole === 'switch' || effRole === 'radio') {
                            entry.checked = __waReadChecked(d, el);
                        } else if (effRole === 'combobox' || effRole === 'listbox' || effRole === 'slider' || effRole === 'spinbutton') {
                            var cv = __waReadControlValue(w, el, REDACT);
                            if (cv) { entry.value = cv.substring(0, 160); }
                        }
                        if (__waIsDisabled(el)) { entry.disabled = true; }
                        if (tagUp === 'A') {
                            var href = el.getAttribute('href');
                            if (href) { entry.href = String(href).substring(0, 200); }
                        }
                        items.push(entry);
                    }
                    w.__webauto_refs = { map: map, createdAt: Date.now() };
                    window.__webauto_refs = w.__webauto_refs;
                    var bodyText = '';
                    if (d && d.body) {
                        bodyText = __waTrim(d.body.innerText || d.body.textContent || '');
                        if (bodyText.length > MAX_TXT) {
                            bodyText = bodyText.substring(0, MAX_TXT);
                        }
                    }
                    return JSON.stringify({
                        url: String(w.location ? w.location.href : ''),
                        title: String(d && d.title ? d.title : ''),
                        readyState: String(d && d.readyState ? d.readyState : ''),
                        scrollY: Math.round(w.scrollY || w.pageYOffset || 0),
                        scrollHeight: Math.round((d.documentElement && d.documentElement.scrollHeight) || (d.body && d.body.scrollHeight) || 0),
                        viewportWidth: Math.round(w.innerWidth || 0),
                        viewportHeight: Math.round(w.innerHeight || 0),
                        frameDepth: FRAME_PATH.length,
                        elementCount: items.length,
                        elements: items,
                        text: bodyText
                    });
                })();
                """;
    }

    static String clickScript(
            List<String> framePath,
            String target,
            boolean performDomClick,
            String button,
            int clickCount,
            List<String> modifiers) {
        String normButton = (button != null) ? button.trim().toLowerCase() : "left";
        int safeCount = Math.clamp(clickCount, 1, 3);
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + KEY_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var DO_CLICK = " + performDomClick + ";\n"
                + "var BUTTON = " + toJsLiteral(normButton) + ";\n"
                + "var CLICK_COUNT = " + safeCount + ";\n"
                + "var MODS = " + toJsLiteral((modifiers != null) ? modifiers : List.of()) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var el = __waResolveInDoc(d, w, TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    if (__waIsDisabled(el)) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    __waScrollContextAndElement(ctx, el);
                    var off = __waContextOffset(ctx);
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    var localCx = Math.round(rect.left + rect.width / 2);
                    var localCy = Math.round(rect.top + rect.height / 2);
                    var cx = Math.round(rect.left + off.x + rect.width / 2);
                    var cy = Math.round(rect.top + off.y + rect.height / 2);
                    var tag = el.tagName ? el.tagName.toLowerCase() : '';
                    var text = __waElementText(el).substring(0, 120);
                    var href = (el.getAttribute && el.getAttribute('href')) ? String(el.getAttribute('href')) : '';
                    var isFile = (tag === 'input' && String(el.type || '').toLowerCase() === 'file');
                    if (DO_CLICK) {
                        var modProps = __waParseKeySpec('x', MODS);
                        var btnCode = (BUTTON === 'right') ? 2 : ((BUTTON === 'middle') ? 1 : 0);
                        try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                        if (BUTTON === 'left' && CLICK_COUNT === 1 && (!MODS || MODS.length === 0)) {
                            try { el.click(); }
                            catch (err) {
                                var ev = d.createEvent ? d.createEvent('MouseEvents') : null;
                                if (ev) {
                                    ev.initMouseEvent('click', true, true, w, 1, localCx, localCy, localCx, localCy, false, false, false, false, 0, null);
                                    el.dispatchEvent(ev);
                                }
                            }
                        } else {
                            var baseOpts = {
                                bubbles: true, cancelable: true, view: w, button: btnCode,
                                buttons: (btnCode === 2 ? 2 : (btnCode === 1 ? 4 : 1)),
                                clientX: localCx, clientY: localCy,
                                ctrlKey: modProps.ctrlKey, shiftKey: modProps.shiftKey,
                                altKey: modProps.altKey, metaKey: modProps.metaKey
                            };
                            for (var c = 1; c <= CLICK_COUNT; c++) {
                                baseOpts.detail = c;
                                try {
                                    el.dispatchEvent(new w.MouseEvent('mousedown', baseOpts));
                                    el.dispatchEvent(new w.MouseEvent('mouseup', baseOpts));
                                    if (BUTTON === 'right') {
                                        el.dispatchEvent(new w.MouseEvent('contextmenu', baseOpts));
                                    } else {
                                        el.dispatchEvent(new w.MouseEvent('click', baseOpts));
                                    }
                                } catch (ignored) {}
                            }
                            if (BUTTON === 'left' && CLICK_COUNT >= 2) {
                                try {
                                    baseOpts.detail = CLICK_COUNT;
                                    el.dispatchEvent(new w.MouseEvent('dblclick', baseOpts));
                                } catch (ignored) {}
                            }
                        }
                    }
                    return JSON.stringify({
                        ok: true,
                        tag: tag,
                        text: text,
                        label: __waLabelFor(d, w, el),
                        href: href,
                        isPassword: __waIsPassword(w, el),
                        isFileInput: isFile,
                        rect: {
                            x: cx, y: cy,
                            left: Math.round(rect.left + off.x),
                            top: Math.round(rect.top + off.y),
                            w: Math.round(rect.width),
                            h: Math.round(rect.height)
                        }
                    });
                })();
                """;
    }

    static String hoverScript(List<String> framePath, String target, boolean performDomHover) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var DO_HOVER = " + performDomHover + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var el = __waResolveInDoc(d, w, TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    __waScrollContextAndElement(ctx, el);
                    var off = __waContextOffset(ctx);
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    var localCx = Math.round(rect.left + rect.width / 2);
                    var localCy = Math.round(rect.top + rect.height / 2);
                    if (DO_HOVER) {
                        var evNames = ['pointerover', 'mouseover', 'pointerenter', 'mouseenter', 'mousemove'];
                        for (var i = 0; i < evNames.length; i++) {
                            var name = evNames[i];
                            var bubbles = (name !== 'pointerenter' && name !== 'mouseenter');
                            try {
                                el.dispatchEvent(new w.MouseEvent(name, {
                                    bubbles: bubbles, cancelable: true, view: w, clientX: localCx, clientY: localCy
                                }));
                            } catch (ignored) {}
                        }
                    }
                    return JSON.stringify({
                        ok: true,
                        tag: el.tagName ? el.tagName.toLowerCase() : '',
                        text: __waElementText(el).substring(0, 120),
                        label: __waLabelFor(d, w, el),
                        rect: {
                            x: Math.round(rect.left + off.x + rect.width / 2),
                            y: Math.round(rect.top + off.y + rect.height / 2),
                            w: Math.round(rect.width),
                            h: Math.round(rect.height)
                        }
                    });
                })();
                """;
    }

    static String dragAndDropScript(
            List<String> framePath, String sourceTarget, String destTarget, boolean performDomEvents) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var SRC = " + toJsLiteral(sourceTarget) + ";\n"
                + "var DST = " + toJsLiteral(destTarget) + ";\n"
                + "var DO_DOM = " + performDomEvents + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var srcEl = __waResolveInDoc(d, w, SRC);
                    if (!srcEl) { return JSON.stringify({ ok: false, error: 'not_found', target: SRC }); }
                    var dstEl = __waResolveInDoc(d, w, DST);
                    if (!dstEl) { return JSON.stringify({ ok: false, error: 'not_found', target: DST }); }
                    __waScrollContextAndElement(ctx, srcEl);
                    var sr = srcEl.getBoundingClientRect ? srcEl.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    __waScrollContextAndElement(ctx, dstEl);
                    var dr = dstEl.getBoundingClientRect ? dstEl.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    var off = __waContextOffset(ctx);
                    if (DO_DOM) {
                        var sx = Math.round(sr.left + sr.width / 2);
                        var sy = Math.round(sr.top + sr.height / 2);
                        var dx = Math.round(dr.left + dr.width / 2);
                        var dy = Math.round(dr.top + dr.height / 2);
                        var dt = null;
                        try { if (typeof w.DataTransfer === 'function') { dt = new w.DataTransfer(); } } catch (ignored) {}
                        try { srcEl.dispatchEvent(new w.MouseEvent('mousedown', { bubbles: true, cancelable: true, view: w, button: 0, buttons: 1, clientX: sx, clientY: sy })); } catch (ignored) {}
                        var dragCtor = (typeof w.DragEvent === 'function') ? w.DragEvent : w.MouseEvent;
                        try {
                            var startEv = new dragCtor('dragstart', { bubbles: true, cancelable: true, view: w, clientX: sx, clientY: sy });
                            if (dt && !startEv.dataTransfer) { try { Object.defineProperty(startEv, 'dataTransfer', { value: dt }); } catch (ignored) {} }
                            srcEl.dispatchEvent(startEv);
                        } catch (ignored) {}
                        try {
                            var enterEv = new dragCtor('dragenter', { bubbles: true, cancelable: true, view: w, clientX: dx, clientY: dy });
                            if (dt && !enterEv.dataTransfer) { try { Object.defineProperty(enterEv, 'dataTransfer', { value: dt }); } catch (ignored) {} }
                            dstEl.dispatchEvent(enterEv);
                        } catch (ignored) {}
                        try {
                            var overEv = new dragCtor('dragover', { bubbles: true, cancelable: true, view: w, clientX: dx, clientY: dy });
                            if (dt && !overEv.dataTransfer) { try { Object.defineProperty(overEv, 'dataTransfer', { value: dt }); } catch (ignored) {} }
                            dstEl.dispatchEvent(overEv);
                        } catch (ignored) {}
                        try {
                            var dropEv = new dragCtor('drop', { bubbles: true, cancelable: true, view: w, clientX: dx, clientY: dy });
                            if (dt && !dropEv.dataTransfer) { try { Object.defineProperty(dropEv, 'dataTransfer', { value: dt }); } catch (ignored) {} }
                            dstEl.dispatchEvent(dropEv);
                        } catch (ignored) {}
                        try { srcEl.dispatchEvent(new dragCtor('dragend', { bubbles: true, cancelable: true, view: w, clientX: dx, clientY: dy })); } catch (ignored) {}
                        try { dstEl.dispatchEvent(new w.MouseEvent('mouseup', { bubbles: true, cancelable: true, view: w, button: 0, clientX: dx, clientY: dy })); } catch (ignored) {}
                    }
                    return JSON.stringify({
                        ok: true,
                        from: {
                            x: Math.round(sr.left + off.x + sr.width / 2),
                            y: Math.round(sr.top + off.y + sr.height / 2),
                            w: Math.round(sr.width),
                            h: Math.round(sr.height)
                        },
                        to: {
                            x: Math.round(dr.left + off.x + dr.width / 2),
                            y: Math.round(dr.top + off.y + dr.height / 2),
                            w: Math.round(dr.width),
                            h: Math.round(dr.height)
                        }
                    });
                })();
                """;
    }

    static String focusScript(List<String> framePath, String target) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!el) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    __waScrollContextAndElement(ctx, el);
                    try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                    try { el.dispatchEvent(new ctx.win.FocusEvent('focus', { bubbles: false })); } catch (ignored) {}
                    try { el.dispatchEvent(new ctx.win.FocusEvent('focusin', { bubbles: true })); } catch (ignored) {}
                    return JSON.stringify({
                        ok: true,
                        tag: el.tagName ? el.tagName.toLowerCase() : '',
                        focused: (ctx.doc.activeElement === el)
                    });
                })();
                """;
    }

    static String clearScript(List<String> framePath, String target) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + NATIVE_VALUE_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var rawEl = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!rawEl) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var el = __waFollowLabelControl(ctx.doc, rawEl, null);
                    if (__waIsDisabled(el)) { return JSON.stringify({ ok: false, error: 'disabled', target: TARGET }); }
                    __waScrollContextAndElement(ctx, el);
                    try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                    if (!__waSetNativeValue(ctx.win, el, '')) {
                        return JSON.stringify({ ok: false, error: 'not_editable', tag: el.tagName ? el.tagName.toLowerCase() : '' });
                    }
                    return JSON.stringify({ ok: true, cleared: true });
                })();
                """;
    }

    static String typeScript(List<String> framePath, String target, String text, boolean clear, boolean submit) {
        String safeText = (text != null) ? text : "";
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + NATIVE_VALUE_JS
                + KEY_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var VALUE = " + toJsLiteral(safeText) + ";\n"
                + "var CLEAR = " + clear + ";\n"
                + "var SUBMIT = " + submit + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var rawEl = __waResolveInDoc(d, w, TARGET);
                    if (!rawEl) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    var el = __waFollowLabelControl(d, rawEl, null);
                    if (__waIsDisabled(el)) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    __waScrollContextAndElement(ctx, el);
                    try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                    var tag = el.tagName ? el.tagName.toLowerCase() : '';
                    var existing = (tag === 'input' || tag === 'textarea')
                        ? String(el.value || '')
                        : String(el.textContent || '');
                    var next = CLEAR ? VALUE : (existing + VALUE);
                    if (!__waSetNativeValue(w, el, next)) {
                        return JSON.stringify({ ok: false, error: 'not_editable', tag: tag });
                    }
                    if (SUBMIT) {
                        var props = __waMakeKeyProps('Enter');
                        var prevented = false;
                        try {
                            prevented = !el.dispatchEvent(new w.KeyboardEvent('keydown', props));
                            el.dispatchEvent(new w.KeyboardEvent('keypress', props));
                            el.dispatchEvent(new w.KeyboardEvent('keyup', props));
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
                        isPassword: __waIsPassword(w, el),
                        label: __waLabelFor(d, w, el),
                        typedLength: VALUE.length
                    });
                })();
                """;
    }

    static String typePrepareScript(List<String> framePath, String target, boolean clear) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + NATIVE_VALUE_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var CLEAR = " + clear + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var rawEl = __waResolveInDoc(d, w, TARGET);
                    if (!rawEl) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var el = __waFollowLabelControl(d, rawEl, null);
                    if (__waIsDisabled(el)) { return JSON.stringify({ ok: false, error: 'disabled', target: TARGET }); }
                    var tag = el.tagName ? el.tagName.toLowerCase() : '';
                    var isEdit = (tag === 'input' || tag === 'textarea' || __waIsContentEditable(el));
                    if (!isEdit) {
                        return JSON.stringify({ ok: false, error: 'not_editable', tag: tag });
                    }
                    __waScrollContextAndElement(ctx, el);
                    try { if (typeof el.focus === 'function') { el.focus(); } } catch (ignored) {}
                    if (CLEAR) {
                        __waSetNativeValue(w, el, '');
                    } else if (tag === 'input' || tag === 'textarea') {
                        try {
                            var len = String(el.value || '').length;
                            if (typeof el.setSelectionRange === 'function') {
                                el.setSelectionRange(len, len);
                            }
                        } catch (ignored) {}
                    }
                    return JSON.stringify({
                        ok: true,
                        tag: tag,
                        isPassword: __waIsPassword(w, el),
                        label: __waLabelFor(d, w, el)
                    });
                })();
                """;
    }

    static String typeAppendCharScript(List<String> framePath, String target, String ch) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + NATIVE_VALUE_JS
                + KEY_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var CH = " + toJsLiteral((ch != null) ? ch : "") + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var w = ctx.win;
                    var rawEl = __waResolveInDoc(ctx.doc, w, TARGET);
                    if (!rawEl) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var el = __waFollowLabelControl(ctx.doc, rawEl, null);
                    var props = __waMakeKeyProps(CH);
                    try { el.dispatchEvent(new w.KeyboardEvent('keydown', props)); } catch (ignored) {}
                    try { el.dispatchEvent(new w.KeyboardEvent('keypress', props)); } catch (ignored) {}
                    var tag = el.tagName ? el.tagName.toUpperCase() : '';
                    var cur = (tag === 'INPUT' || tag === 'TEXTAREA') ? String(el.value || '') : String(el.textContent || '');
                    __waSetNativeValue(w, el, cur + CH);
                    try { el.dispatchEvent(new w.KeyboardEvent('keyup', props)); } catch (ignored) {}
                    return JSON.stringify({ ok: true });
                })();
                """;
    }

    static String submitFocusedElementScript(List<String> framePath, String target) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + KEY_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var rawEl = TARGET ? __waResolveInDoc(ctx.doc, ctx.win, TARGET) : (ctx.doc.activeElement || ctx.doc.body);
                    if (!rawEl) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var el = TARGET ? __waFollowLabelControl(ctx.doc, rawEl, null) : rawEl;
                    var props = __waMakeKeyProps('Enter');
                    var prevented = false;
                    try {
                        prevented = !el.dispatchEvent(new ctx.win.KeyboardEvent('keydown', props));
                        el.dispatchEvent(new ctx.win.KeyboardEvent('keypress', props));
                        el.dispatchEvent(new ctx.win.KeyboardEvent('keyup', props));
                    } catch (ignored) {}
                    if (!prevented && el.form) {
                        try {
                            if (typeof el.form.requestSubmit === 'function') { el.form.requestSubmit(); }
                            else { el.form.submit(); }
                        } catch (ignored) {}
                    }
                    return JSON.stringify({ ok: true });
                })();
                """;
    }

    static String selectScript(List<String> framePath, String target, JsonElement valuesOrSingle) {
        JsonElement safeVal = (valuesOrSingle != null) ? valuesOrSingle : new JsonPrimitive("");
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + NATIVE_VALUE_JS
                + CUSTOM_SELECT_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var WANTED = " + toJsLiteral(safeVal) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    var info = __waClassifyCustomSelect(ctx.doc, el, 0);
                    if (!info || !info.el) {
                        return JSON.stringify({ ok: false, error: 'not_select', target: TARGET });
                    }
                    var ctrl = info.el;
                    if (__waIsDisabled(ctrl)) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    var listWanted = (Object.prototype.toString.call(WANTED) === '[object Array]') ? WANTED : [WANTED];
                    if (info.mode === 'native') {
                        function matchOptionIndex(sel, item) {
                            if (typeof item === 'number') {
                                return (item >= 0 && item < sel.options.length) ? item : -1;
                            }
                            var s = (item == null) ? '' : String(item);
                            if (/^index=(\\d+)$/i.test(s.trim())) {
                                var idx = parseInt(s.trim().substring(6), 10);
                                return (idx >= 0 && idx < sel.options.length) ? idx : -1;
                            }
                            var sTrim = s.trim();
                            var sLow = sTrim.toLowerCase();
                            var ciIdx = -1;
                            for (var i = 0; i < sel.options.length; i++) {
                                var o = sel.options[i];
                                var oVal = String(o.value);
                                var oTxt = __waTrim(o.text);
                                if (oVal === s || oTxt === sTrim) { return i; }
                                if (ciIdx < 0 && (oVal.toLowerCase() === sLow || oTxt.toLowerCase() === sLow)) {
                                    ciIdx = i;
                                }
                            }
                            return ciIdx;
                        }
                        var matchedIndices = [];
                        for (var wIdx = 0; wIdx < listWanted.length; wIdx++) {
                            var m = matchOptionIndex(ctrl, listWanted[wIdx]);
                            if (m < 0) {
                                return JSON.stringify({ ok: false, error: 'option_not_found', wanted: String(listWanted[wIdx]) });
                            }
                            matchedIndices.push(m);
                        }
                        if (ctrl.multiple && matchedIndices.length >= 1) {
                            for (var oi = 0; oi < ctrl.options.length; oi++) {
                                ctrl.options[oi].selected = (matchedIndices.indexOf(oi) >= 0);
                            }
                        } else if (matchedIndices.length > 0) {
                            ctrl.selectedIndex = matchedIndices[matchedIndices.length - 1];
                        }
                        try { ctrl.dispatchEvent(new ctx.win.Event('input', { bubbles: true })); } catch (ignored) {}
                        try { ctrl.dispatchEvent(new ctx.win.Event('change', { bubbles: true })); } catch (ignored) {}
                        var valuesOut = [];
                        for (var si = 0; si < matchedIndices.length; si++) {
                            valuesOut.push(String(ctrl.options[matchedIndices[si]].value));
                        }
                        var firstChosen = (matchedIndices.length > 0) ? ctrl.options[matchedIndices[0]] : null;
                        return JSON.stringify({
                            ok: true,
                            mode: 'native',
                            value: firstChosen ? String(firstChosen.value) : '',
                            text: firstChosen ? __waTrim(firstChosen.text) : '',
                            values: valuesOut
                        });
                    }
                    if (info.mode === 'datalist') {
                        var dlOpts = (info.listEl.options && info.listEl.options.length)
                            ? info.listEl.options
                            : (info.listEl.querySelectorAll ? info.listEl.querySelectorAll('option') : []);
                        var dlItem = listWanted.length > 0 ? listWanted[listWanted.length - 1] : '';
                        function readDlValue(doptNode) {
                            if (doptNode.value != null && doptNode.value !== '') { return String(doptNode.value); }
                            var attrV = doptNode.getAttribute ? doptNode.getAttribute('value') : null;
                            if (attrV != null && attrV !== '') { return String(attrV); }
                            return __waTrim(doptNode.textContent || '');
                        }
                        function readDlLabel(doptNode) {
                            if (doptNode.label) { return __waTrim(doptNode.label); }
                            return doptNode.getAttribute ? __waTrim(doptNode.getAttribute('label')) : '';
                        }
                        var dlMatched = -1;
                        if (typeof dlItem === 'number') {
                            if (dlItem >= 0 && dlItem < dlOpts.length) { dlMatched = dlItem; }
                        } else {
                            var ds = (dlItem == null) ? '' : String(dlItem);
                            var dsTrim = __waTrim(ds);
                            if (/^index=(\\d+)$/i.test(dsTrim)) {
                                var didx = parseInt(dsTrim.substring(6), 10);
                                if (didx >= 0 && didx < dlOpts.length) { dlMatched = didx; }
                            } else {
                                var dsLow = dsTrim.toLowerCase();
                                var dlCiMatched = -1;
                                for (var di = 0; di < dlOpts.length; di++) {
                                    var dopt = dlOpts[di];
                                    var dv = readDlValue(dopt);
                                    var dl = readDlLabel(dopt);
                                    var dt = __waTrim(dopt.textContent || '');
                                    if (dv === ds || (dl && dl === dsTrim) || (dt && dt === dsTrim)) { dlMatched = di; break; }
                                    if (dlCiMatched < 0) {
                                        var dvL = dv.toLowerCase();
                                        var dlL = dl ? dl.toLowerCase() : '';
                                        var dtL = dt ? dt.toLowerCase() : '';
                                        if (dvL === dsLow || (dlL && dlL === dsLow) || (dtL && dtL === dsLow)) {
                                            dlCiMatched = di;
                                        }
                                    }
                                }
                                if (dlMatched < 0) { dlMatched = dlCiMatched; }
                            }
                        }
                        if (dlMatched < 0) {
                            return JSON.stringify({ ok: false, error: 'option_not_found', wanted: String(dlItem) });
                        }
                        var chosenOpt = dlOpts[dlMatched];
                        var chosenVal = readDlValue(chosenOpt);
                        var chosenTxt = readDlLabel(chosenOpt) || __waTrim(chosenOpt.textContent || '') || chosenVal;
                        __waScrollContextAndElement(ctx, ctrl);
                        try { if (typeof ctrl.focus === 'function') { ctrl.focus(); } } catch (ignored) {}
                        __waSetNativeValue(ctx.win, ctrl, chosenVal);
                        return JSON.stringify({
                            ok: true,
                            mode: 'datalist',
                            value: chosenVal,
                            text: chosenTxt,
                            values: [chosenVal]
                        });
                    }
                    __waScrollContextAndElement(ctx, ctrl);
                    var off = __waContextOffset(ctx);
                    var rect = ctrl.getBoundingClientRect ? ctrl.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    var isMulti = (listWanted.length > 1);
                    if (!isMulti && ctrl.getAttribute) {
                        if (__waTrim(ctrl.getAttribute('aria-multiselectable')).toLowerCase() === 'true') {
                            isMulti = true;
                        } else {
                            var ctrlIds = __waTrim(ctrl.getAttribute('aria-controls') || '').split(/\\s+/);
                            for (var ci = 0; ci < ctrlIds.length; ci++) {
                                var lb = ctrlIds[ci] && ctx.doc.getElementById ? ctx.doc.getElementById(ctrlIds[ci]) : null;
                                if (lb && lb.getAttribute && __waTrim(lb.getAttribute('aria-multiselectable')).toLowerCase() === 'true') {
                                    isMulti = true;
                                    break;
                                }
                            }
                        }
                    }
                    var isInput = !!(ctrl.tagName && ctrl.tagName.toUpperCase() === 'INPUT');
                    var expAttr = ctrl.getAttribute ? __waTrim(ctrl.getAttribute('aria-expanded')).toLowerCase() : '';
                    var isOpen = (info.kind === 'listbox')
                        ? true
                        : (expAttr === 'true'
                            ? true
                            : (expAttr === 'false'
                                ? false
                                : (__waCollectCustomOptions(ctx.doc, ctx.win, ctrl, true).length > 0)));
                    return JSON.stringify({
                        ok: true,
                        mode: 'custom',
                        kind: info.kind,
                        isOpen: isOpen,
                        isInput: isInput,
                        isMulti: isMulti,
                        rect: {
                            x: Math.round(rect.left + off.x + (rect.width / 2)),
                            y: Math.round(rect.top + off.y + (rect.height / 2)),
                            w: Math.round(rect.width),
                            h: Math.round(rect.height)
                        }
                    });
                })();
                """;
    }

    static String openCustomComboboxScript(List<String> framePath, String target) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + TRIGGER_CLICK_JS
                + CUSTOM_SELECT_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!el) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var info = __waClassifyCustomSelect(ctx.doc, el, 0);
                    var ctrl = (info && info.el) ? info.el : el;
                    if (__waIsDisabled(ctrl)) { return JSON.stringify({ ok: false, error: 'disabled', target: TARGET }); }
                    __waScrollContextAndElement(ctx, ctrl);
                    __waTriggerClick(ctx.doc, ctx.win, ctrl, true);
                    return JSON.stringify({ ok: true, opened: true });
                })();
                """;
    }

    static String filterCustomComboboxScript(List<String> framePath, String target, String queryText) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + NATIVE_VALUE_JS
                + CUSTOM_SELECT_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var QUERY = " + toJsLiteral((queryText != null) ? queryText : "") + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!el) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var info = __waClassifyCustomSelect(ctx.doc, el, 0);
                    var ctrl = (info && info.el) ? info.el : el;
                    var inp = __waFindComboboxSearchInput(ctx.doc, ctx.win, ctrl);
                    if (!inp || __waIsDisabled(inp)) {
                        return JSON.stringify({ ok: true, filtered: false });
                    }
                    __waScrollContextAndElement(ctx, inp);
                    try { if (typeof inp.focus === 'function') { inp.focus(); } } catch (ignored) {}
                    __waSetNativeValue(ctx.win, inp, QUERY);
                    return JSON.stringify({ ok: true, filtered: true });
                })();
                """;
    }

    static String selectCustomOptionScript(
            List<String> framePath,
            String target,
            JsonElement wantedItem,
            boolean performDomClick,
            boolean isMulti) {
        JsonElement safeItem = (wantedItem != null) ? wantedItem : new JsonPrimitive("");
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + TRIGGER_CLICK_JS
                + CUSTOM_SELECT_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var WANTED_ITEM = " + toJsLiteral(safeItem) + ";\n"
                + "var APPLY_OPT_CLICK = " + performDomClick + ";\n"
                + "var IS_MULTI = " + isMulti + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!el) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var info = __waClassifyCustomSelect(ctx.doc, el, 0);
                    var ctrl = (info && info.el) ? info.el : el;
                    var opts = __waCollectCustomOptions(ctx.doc, ctx.win, ctrl);
                    var opt = __waMatchCustomOption(opts, WANTED_ITEM);
                    if (!opt) {
                        var hasSearch = !!__waFindComboboxSearchInput(ctx.doc, ctx.win, ctrl);
                        return JSON.stringify({
                            ok: true,
                            status: 'not_ready',
                            optionCount: opts.length,
                            hasSearchInput: hasSearch
                        });
                    }
                    if (__waIsDisabled(opt)) {
                        return JSON.stringify({ ok: false, error: 'disabled', wanted: String(WANTED_ITEM) });
                    }
                    var optDv = opt.getAttribute ? opt.getAttribute('data-value') : null;
                    var optVa = opt.getAttribute ? opt.getAttribute('value') : null;
                    var optTxt = __waElementText(opt) || (opt.getAttribute ? __waTrim(opt.getAttribute('aria-label')) : '');
                    var optVal = (optDv != null && optDv !== '') ? String(optDv)
                        : ((optVa != null && optVa !== '') ? String(optVa) : (optTxt || ''));
                    if (!optTxt) { optTxt = optVal; }
                    if (IS_MULTI && opt.getAttribute && __waTrim(opt.getAttribute('aria-selected')).toLowerCase() === 'true') {
                        return JSON.stringify({ ok: true, status: 'selected', value: optVal, text: optTxt });
                    }
                    __waScrollContextAndElement(ctx, opt);
                    if (APPLY_OPT_CLICK) {
                        __waTriggerClick(ctx.doc, ctx.win, opt, true);
                        return JSON.stringify({ ok: true, status: 'selected', value: optVal, text: optTxt });
                    }
                    var off = __waContextOffset(ctx);
                    var rect = opt.getBoundingClientRect ? opt.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    return JSON.stringify({
                        ok: true,
                        status: 'need_click',
                        value: optVal,
                        text: optTxt,
                        rect: {
                            x: Math.round(rect.left + off.x + (rect.width / 2)),
                            y: Math.round(rect.top + off.y + (rect.height / 2)),
                            w: Math.round(rect.width),
                            h: Math.round(rect.height)
                        }
                    });
                })();
                """;
    }

    static String checkScript(List<String> framePath, String target, boolean checked, boolean performDomClick) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + CHECKABLE_JS
                + TRIGGER_CLICK_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + "var WANTED = " + checked + ";\n"
                + "var APPLY_CLICK = " + performDomClick + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var rawEl = __waResolveInDoc(d, w, TARGET);
                    if (!rawEl) {
                        return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                    }
                    var info = __waFindCheckable(d, rawEl);
                    if (!info || !info.el) {
                        return JSON.stringify({ ok: false, error: 'not_checkable', target: TARGET });
                    }
                    var ctrl = info.el;
                    if (__waIsDisabled(ctrl)) {
                        return JSON.stringify({ ok: false, error: 'disabled', target: TARGET });
                    }
                    if (info.kind === 'native') {
                        if (Boolean(ctrl.checked) !== WANTED) {
                            var proto = w.HTMLInputElement && w.HTMLInputElement.prototype;
                            var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'checked') : null;
                            if (desc && typeof desc.set === 'function') {
                                desc.set.call(ctrl, WANTED);
                            } else {
                                ctrl.checked = WANTED;
                            }
                            try { ctrl.dispatchEvent(new w.Event('input', { bubbles: true })); } catch (ignored) {}
                            try { ctrl.dispatchEvent(new w.Event('change', { bubbles: true })); } catch (ignored) {}
                        }
                        return JSON.stringify({
                            ok: true,
                            checked: Boolean(ctrl.checked),
                            kind: 'native',
                            needsClick: false
                        });
                    }
                    var cur = __waReadChecked(d, ctrl);
                    if (cur === WANTED) {
                        return JSON.stringify({
                            ok: true,
                            checked: cur,
                            kind: 'aria',
                            role: info.role,
                            needsClick: false
                        });
                    }
                    __waScrollContextAndElement(ctx, ctrl);
                    if (APPLY_CLICK) {
                        __waTriggerClick(d, w, ctrl, true);
                        return JSON.stringify({
                            ok: true,
                            checked: __waReadChecked(d, ctrl),
                            kind: 'aria',
                            role: info.role,
                            needsClick: false
                        });
                    }
                    var off = __waContextOffset(ctx);
                    var rect = ctrl.getBoundingClientRect ? ctrl.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    return JSON.stringify({
                        ok: true,
                        checked: cur,
                        kind: 'aria',
                        role: info.role,
                        needsClick: true,
                        rect: {
                            x: Math.round(rect.left + off.x + (rect.width / 2)),
                            y: Math.round(rect.top + off.y + (rect.height / 2)),
                            w: Math.round(rect.width),
                            h: Math.round(rect.height)
                        }
                    });
                })();
                """;
    }

    static String readCheckedStateScript(List<String> framePath, String target) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + CHECKABLE_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var rawEl = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!rawEl) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    var info = __waFindCheckable(ctx.doc, rawEl);
                    var ctrl = (info && info.el) ? info.el : rawEl;
                    return JSON.stringify({ ok: true, checked: __waReadChecked(ctx.doc, ctrl) });
                })();
                """;
    }

    static String pressKeyScript(List<String> framePath, String key) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + KEY_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var KEY = " + toJsLiteral(key) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var target = d.activeElement || d.body || d.documentElement;
                    if (!target) {
                        return JSON.stringify({ ok: false, error: 'no_target' });
                    }
                    var props = __waMakeKeyProps(KEY);
                    var notCancelled = true;
                    try {
                        notCancelled = target.dispatchEvent(new w.KeyboardEvent('keydown', props));
                        if (!props.ctrlKey && !props.altKey && !props.metaKey) {
                            target.dispatchEvent(new w.KeyboardEvent('keypress', props));
                        }
                        target.dispatchEvent(new w.KeyboardEvent('keyup', props));
                    } catch (ignored) {}
                    if (notCancelled && (props.ctrlKey || props.metaKey) && String(props.key).toLowerCase() === 'a') {
                        var tTag = target.tagName ? target.tagName.toUpperCase() : '';
                        if ((tTag === 'INPUT' || tTag === 'TEXTAREA') && typeof target.select === 'function') {
                            try { target.select(); } catch (ignored) {}
                        }
                    } else if (props.key === 'Enter' && notCancelled && !props.ctrlKey && !props.altKey && !props.metaKey) {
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

    static String scrollScript(List<String> framePath, String direction, int amount, String target) {
        String dir = (direction != null) ? direction.trim().toLowerCase() : "down";
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var DIR = " + toJsLiteral(dir) + ";\n"
                + "var AMOUNT = " + amount + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    if (TARGET) {
                        var el = __waResolveInDoc(d, w, TARGET);
                        if (!el) {
                            return JSON.stringify({ ok: false, error: 'not_found', target: TARGET });
                        }
                        __waScrollContextAndElement(ctx, el);
                    } else if (DIR === 'top') {
                        w.scrollTo(0, 0);
                    } else if (DIR === 'bottom') {
                        var maxH = (d.documentElement && d.documentElement.scrollHeight) || (d.body && d.body.scrollHeight) || 0;
                        w.scrollTo(0, maxH);
                    } else if (DIR === 'up') {
                        w.scrollBy(0, -AMOUNT);
                    } else if (DIR === 'left') {
                        w.scrollBy(-AMOUNT, 0);
                    } else if (DIR === 'right') {
                        w.scrollBy(AMOUNT, 0);
                    } else {
                        w.scrollBy(0, AMOUNT);
                    }
                    return JSON.stringify({
                        ok: true,
                        scrollX: Math.round(w.scrollX || w.pageXOffset || 0),
                        scrollY: Math.round(w.scrollY || w.pageYOffset || 0)
                    });
                })();
                """;
    }

    static String conditionScript(List<String> framePath, JsonObject cond, boolean redactPasswords) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + CHECKABLE_JS
                + CONTROL_VALUE_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var COND = " + toJsLiteral(cond) + ";\n"
                + "var REDACT = " + redactPasswords + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, matched: false, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var url = String(w.location ? w.location.href : '');
                    var ready = String(d && d.readyState ? d.readyState : '');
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
                    if (matched && (COND.text || COND.textGone)) {
                        var bodyText = (d && d.body) ? String(d.body.innerText || d.body.textContent || '') : '';
                        if (COND.text && bodyText.indexOf(String(COND.text)) < 0) { matched = false; }
                        if (matched && COND.textGone && bodyText.indexOf(String(COND.textGone)) >= 0) { matched = false; }
                    }
                    var targetSel = COND.target ? String(COND.target) : (COND.selector ? String(COND.selector) : '');
                    if (matched && targetSel) {
                        var needCount = (typeof COND.count === 'number')
                            || (typeof COND.minCount === 'number')
                            || (typeof COND.maxCount === 'number');
                        var matches = null;
                        var el = null;
                        try {
                            if (needCount) {
                                matches = __waResolveAllInDoc(d, w, targetSel);
                                el = matches.length > 0 ? matches[0] : null;
                            } else {
                                el = __waResolveInDoc(d, w, targetSel);
                            }
                        } catch (selErr) {
                            return JSON.stringify({ ok: false, matched: false, error: String(selErr) });
                        }
                        if (needCount) {
                            if (typeof COND.count === 'number' && matches.length !== COND.count) { matched = false; }
                            if (matched && typeof COND.minCount === 'number' && matches.length < COND.minCount) { matched = false; }
                            if (matched && typeof COND.maxCount === 'number' && matches.length > COND.maxCount) { matched = false; }
                        }
                        if (matched && typeof COND.exists === 'boolean') {
                            matched = COND.exists ? !!el : !el;
                        }
                        if (matched && typeof COND.visible === 'boolean') {
                            matched = COND.visible ? !!(el && __waIsVisible(w, el)) : !(el && __waIsVisible(w, el));
                        }
                        if (matched && typeof COND.enabled === 'boolean') {
                            matched = !!el && (COND.enabled ? !__waIsDisabled(el) : __waIsDisabled(el));
                        }
                        if (matched && typeof COND.checked === 'boolean') {
                            matched = !!el && (__waReadChecked(d, el) === COND.checked);
                        }
                        if (matched && COND.state) {
                            var wantState = String(COND.state).toLowerCase();
                            if (wantState === 'hidden' || wantState === 'detached') {
                                matched = !el || (wantState === 'hidden' && !__waIsVisible(w, el));
                            } else if (wantState === 'attached') {
                                matched = !!el;
                            } else if (wantState === 'enabled') {
                                matched = !!(el && !__waIsDisabled(el));
                            } else if (wantState === 'disabled') {
                                matched = !!(el && __waIsDisabled(el));
                            } else {
                                matched = !!(el && __waIsVisible(w, el));
                            }
                        }
                        if (matched && (typeof COND.value !== 'undefined' || typeof COND.valueContains !== 'undefined')) {
                            if (!el) {
                                matched = false;
                            } else {
                                var curVal = __waReadControlValue(w, el, REDACT);
                                if (typeof COND.value !== 'undefined' && curVal !== String(COND.value)) {
                                    matched = false;
                                }
                                if (matched && typeof COND.valueContains !== 'undefined' && curVal.indexOf(String(COND.valueContains)) < 0) {
                                    matched = false;
                                }
                            }
                        }
                        var hasExplicitProp = (typeof COND.exists === 'boolean')
                            || (typeof COND.visible === 'boolean')
                            || (typeof COND.enabled === 'boolean')
                            || (typeof COND.checked === 'boolean')
                            || !!COND.state
                            || (typeof COND.count === 'number')
                            || (typeof COND.minCount === 'number')
                            || (typeof COND.maxCount === 'number')
                            || (typeof COND.value !== 'undefined')
                            || (typeof COND.valueContains !== 'undefined');
                        if (!hasExplicitProp) {
                            matched = !!(el && __waIsVisible(w, el));
                        }
                    }
                    var jsCond = COND.js || COND.expression;
                    if (matched && jsCond) {
                        try {
                            var src = String(jsCond);
                            var fn;
                            try { fn = new w.Function('return (\\n' + src + '\\n)'); }
                            catch (synErr) { fn = new w.Function(src); }
                            matched = !!fn.call(w);
                        } catch (jsErr) {
                            return JSON.stringify({ ok: false, matched: false, error: String(jsErr) });
                        }
                    }
                    return JSON.stringify({ ok: true, matched: matched, url: url, readyState: ready });
                })();
                """;
    }

    static String extractScript(List<String> framePath, JsonElement schema, boolean redactPasswords) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + CHECKABLE_JS
                + CONTROL_VALUE_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var SCHEMA = " + toJsLiteral(schema) + ";\n"
                + "var REDACT = " + redactPasswords + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    function readSingle(el, cfg) {
                        if (!el) { return null; }
                        if (cfg && cfg.checked) {
                            return __waReadChecked(d, el);
                        }
                        if (cfg && cfg.selected) {
                            var targetEl = __waFollowLabelControl(d, el, 'select, [role="listbox"], [role="combobox"]');
                            var sTag = (targetEl && targetEl.tagName) ? targetEl.tagName.toUpperCase() : '';
                            if (sTag === 'SELECT' && targetEl.options) {
                                var outSel = [];
                                for (var si = 0; si < targetEl.options.length; si++) {
                                    if (targetEl.options[si].selected) {
                                        outSel.push(String(targetEl.options[si].value));
                                    }
                                }
                                return outSel;
                            }
                            var lbEl = null;
                            if (targetEl && __waComputeRole(targetEl) === 'listbox') {
                                lbEl = targetEl;
                            } else if (targetEl && targetEl.getAttribute) {
                                var ctrlIds = __waTrim(targetEl.getAttribute('aria-controls') || '').split(/\\s+/);
                                for (var ci = 0; ci < ctrlIds.length; ci++) {
                                    if (ctrlIds[ci] && d.getElementById) {
                                        var cand = d.getElementById(ctrlIds[ci]);
                                        if (cand) { lbEl = cand; break; }
                                    }
                                }
                            }
                            if (lbEl && lbEl.querySelectorAll) {
                                var chosen = lbEl.querySelectorAll('[role="option"][aria-selected="true"]');
                                var outAria = [];
                                for (var ai = 0; ai < chosen.length; ai++) {
                                    if (!__waIsVisible(w, chosen[ai])) { continue; }
                                    var aText = __waElementText(chosen[ai])
                                        || (chosen[ai].getAttribute ? __waTrim(chosen[ai].getAttribute('data-value')) : '');
                                    if (aText) { outAria.push(aText); }
                                }
                                return outAria;
                            }
                            return [];
                        }
                        if (cfg && cfg.attr) {
                            var attrName = String(cfg.attr);
                            var attrVal = el.getAttribute ? el.getAttribute(attrName) : null;
                            if (REDACT && __waIsPassword(w, el) && attrName.toLowerCase() === 'value') {
                                return el.value ? '***' : (attrVal ? '***' : attrVal);
                            }
                            return attrVal;
                        }
                        if (cfg && cfg.html) {
                            if (!REDACT) {
                                return el.innerHTML;
                            }
                            if (__waIsPassword(w, el)) {
                                return '';
                            }
                            if (el.cloneNode && el.querySelectorAll) {
                                var maskSel = 'input, textarea, [autocomplete], [contenteditable]';
                                var origNodes = el.querySelectorAll(maskSel);
                                var pwdIndices = [];
                                for (var pi = 0; pi < origNodes.length; pi++) {
                                    if (__waIsPassword(w, origNodes[pi])) {
                                        pwdIndices.push(pi);
                                    }
                                }
                                if (pwdIndices.length > 0) {
                                    var clone = el.cloneNode(true);
                                    var cloneNodes = clone.querySelectorAll(maskSel);
                                    for (var pIdx = 0; pIdx < pwdIndices.length; pIdx++) {
                                        var idx = pwdIndices[pIdx];
                                        if (idx < cloneNodes.length) {
                                            var cn = cloneNodes[idx];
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
                            }
                            return el.innerHTML;
                        }
                        var tag = el.tagName ? el.tagName.toUpperCase() : '';
                        if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') {
                            if (REDACT && __waIsPassword(w, el)) { return el.value ? '***' : ''; }
                            return el.value;
                        }
                        var role = __waComputeRole(el);
                        if (role === 'slider' || role === 'spinbutton') {
                            return __waReadControlValue(w, el, REDACT);
                        }
                        return __waTrim(el.innerText || el.textContent);
                    }
                    function readTable(tableSel, maxRows) {
                        var tbl = __waResolveInDoc(d, w, tableSel);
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
                            return readSingle(__waResolveInDoc(d, w, spec), null);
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
                            var found = __waResolveAllInDoc(d, w, sel);
                            var lim = (spec.limit && spec.limit > 0) ? spec.limit : 200;
                            var list = [];
                            for (var i = 0; i < found.length && list.length < lim; i++) {
                                list.push(readSingle(found[i], spec));
                            }
                            return list;
                        }
                        return readSingle(__waResolveInDoc(d, w, sel), spec);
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

    static String evalScript(List<String> framePath, String userScript) {
        List<String> safeFp = safeFramePath(framePath);
        String source = (userScript != null) ? userScript : "";
        String contextSetup = safeFp.isEmpty()
                ? "var w = window;\n"
                : (CORE_HELPERS_JS
                    + "var FRAME_PATH = " + toJsLiteral(safeFp) + ";\n"
                    + "var ctx = __waResolveContext(FRAME_PATH);\n"
                    + "if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }\n"
                    + "var w = ctx.win;\n");
        return "(function () {\n"
                + contextSetup
                + "var __src = " + toJsLiteral(source) + ";\n"
                + """
                    try {
                        var __fn;
                        try {
                            __fn = new w.Function('return (\\n' + __src + '\\n)');
                        } catch (syntaxErr) {
                            __fn = new w.Function(__src);
                        }
                        var __res = __fn.call(w);
                        if (__res === undefined) { __res = null; }
                        return JSON.stringify({ ok: true, value: __res });
                    } catch (e) {
                        return JSON.stringify({ ok: false, error: (e && e.message) ? String(e.message) : String(e) });
                    }
                })();
                """;
    }

    static String resolveFileInputScript(List<String> framePath, String targetSelector) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(targetSelector) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { throw new Error('__WA_' + String(ctx.error).toUpperCase() + '__'); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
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

    static String elementRectScript(List<String> framePath, String target) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(target) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!el) { return JSON.stringify({ ok: false, error: 'not_found', target: TARGET }); }
                    __waScrollContextAndElement(ctx, el);
                    var off = __waContextOffset(ctx);
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    if (!rect || rect.width <= 0 || rect.height <= 0) {
                        return JSON.stringify({ ok: false, error: 'not_visible', target: TARGET });
                    }
                    return JSON.stringify({
                        ok: true,
                        rect: {
                            left: rect.left + off.x,
                            top: rect.top + off.y,
                            width: rect.width,
                            height: rect.height,
                            x: Math.round(rect.left + off.x + rect.width / 2),
                            y: Math.round(rect.top + off.y + rect.height / 2)
                        }
                    });
                })();
                """;
    }

    static String inspectTargetScript(List<String> framePath, String targetSelector) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral(targetSelector) + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, error: ctx.error, frame: ctx.frame }); }
                    var el = __waResolveInDoc(ctx.doc, ctx.win, TARGET);
                    if (!el) {
                        return JSON.stringify({ ok: false });
                    }
                    return JSON.stringify({
                        ok: true,
                        tag: el.tagName ? el.tagName.toLowerCase() : '',
                        text: __waElementText(el).substring(0, 120),
                        label: __waLabelFor(ctx.doc, ctx.win, el),
                        href: (el.getAttribute && el.getAttribute('href')) ? String(el.getAttribute('href')) : '',
                        isPassword: __waIsPassword(ctx.win, el)
                    });
                })();
                """;
    }

    static String testTargetScript(List<String> framePath, String target, boolean highlight) {
        return "(function () {\n"
                + CORE_HELPERS_JS
                + SCROLL_OFFSET_JS
                + "var FRAME_PATH = " + toJsLiteral(safeFramePath(framePath)) + ";\n"
                + "var TARGET = " + toJsLiteral((target != null) ? target : "") + ";\n"
                + "var HIGHLIGHT = " + highlight + ";\n"
                + """
                    var ctx = __waResolveContext(FRAME_PATH);
                    if (ctx.error) { return JSON.stringify({ ok: false, found: false, count: 0, error: ctx.error, frame: ctx.frame, target: TARGET }); }
                    var d = ctx.doc;
                    var w = ctx.win;
                    var t = TARGET.trim();
                    var matches = [];
                    if (t) {
                        try {
                            matches = __waResolveAllInDoc(d, w, t);
                        } catch (selErr) {
                            return JSON.stringify({ ok: false, found: false, count: 0, error: String(selErr), target: TARGET });
                        }
                    }
                    var count = matches.length;
                    var first = count > 0 ? matches[0] : null;
                    if (!first) {
                        return JSON.stringify({ ok: true, found: false, count: 0, visible: false, target: TARGET });
                    }
                    var vis = __waIsVisible(w, first);
                    if (HIGHLIGHT) {
                        __waScrollContextAndElement(ctx, first);
                    }
                    var off = __waContextOffset(ctx);
                    var rect = first.getBoundingClientRect ? first.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
                    if (HIGHLIGHT) {
                        try {
                            var prev = d.querySelectorAll('.__wa_test_mark');
                            for (var pi = 0; pi < prev.length; pi++) {
                                if (prev[pi].parentNode) { prev[pi].parentNode.removeChild(prev[pi]); }
                            }
                            var owner = d.body || d.documentElement;
                            if (owner) {
                                var mark = d.createElement('div');
                                mark.className = '__wa_test_mark';
                                mark.style.cssText = 'position:fixed;left:' + rect.left + 'px;top:' + rect.top
                                    + 'px;width:' + rect.width + 'px;height:' + rect.height
                                    + 'px;margin:0;padding:0;border:2px solid #22c55e;background:rgba(34,197,94,0.22);'
                                    + 'z-index:2147483647;pointer-events:none;box-sizing:border-box';
                                owner.appendChild(mark);
                                w.setTimeout(function () {
                                    if (mark.parentNode) { mark.parentNode.removeChild(mark); }
                                }, 1500);
                            }
                        } catch (ignored) {}
                    }
                    var isPwd = __waIsPassword(w, first);
                    return JSON.stringify({
                        ok: true,
                        found: true,
                        count: count,
                        visible: vis,
                        tag: first.tagName ? first.tagName.toLowerCase() : '',
                        id: first.id ? String(first.id) : '',
                        text: isPwd ? '' : __waElementText(first).substring(0, 120),
                        label: __waLabelFor(d, w, first),
                        href: (first.getAttribute && first.getAttribute('href')) ? String(first.getAttribute('href')) : '',
                        isPassword: isPwd,
                        rect: {
                            x: Math.round(rect.left + off.x + (rect.width / 2)),
                            y: Math.round(rect.top + off.y + (rect.height / 2)),
                            w: Math.round(rect.width),
                            h: Math.round(rect.height)
                        },
                        target: TARGET
                    });
                })();
                """;
    }

    static String getStorageScript(String storageType) {
        boolean isSession = "session".equalsIgnoreCase(storageType);
        return "(function () {\n"
                + "var IS_SESSION = " + isSession + ";\n"
                + """
                    try {
                        var st = IS_SESSION ? window.sessionStorage : window.localStorage;
                        if (!st) { return JSON.stringify({ ok: false, error: 'storage_unavailable' }); }
                        var entries = Object.create(null);
                        for (var i = 0; i < st.length; i++) {
                            var k = st.key(i);
                            if (k != null) { entries[k] = st.getItem(k); }
                        }
                        return JSON.stringify({ ok: true, type: IS_SESSION ? 'session' : 'local', entries: entries, count: st.length });
                    } catch (e) {
                        return JSON.stringify({ ok: false, error: (e && e.message) ? String(e.message) : String(e) });
                    }
                })();
                """;
    }

    static String setStorageScript(String storageType, JsonObject entries) {
        boolean isSession = "session".equalsIgnoreCase(storageType);
        return "(function () {\n"
                + "var IS_SESSION = " + isSession + ";\n"
                + "var ENTRIES = " + toJsLiteral((entries != null) ? entries : new JsonObject()) + ";\n"
                + """
                    try {
                        var st = IS_SESSION ? window.sessionStorage : window.localStorage;
                        if (!st) { return JSON.stringify({ ok: false, error: 'storage_unavailable' }); }
                        var keys = Object.keys(ENTRIES);
                        for (var i = 0; i < keys.length; i++) {
                            var k = keys[i];
                            var v = ENTRIES[k];
                            if (v === null || typeof v === 'undefined') {
                                st.removeItem(k);
                            } else {
                                st.setItem(k, (typeof v === 'string') ? v : JSON.stringify(v));
                            }
                        }
                        return JSON.stringify({ ok: true, type: IS_SESSION ? 'session' : 'local', count: st.length });
                    } catch (e) {
                        return JSON.stringify({ ok: false, error: (e && e.message) ? String(e.message) : String(e) });
                    }
                })();
                """;
    }

    static String clearStorageScript(String storageType) {
        boolean isSession = "session".equalsIgnoreCase(storageType);
        return "(function () {\n"
                + "var IS_SESSION = " + isSession + ";\n"
                + """
                    try {
                        var st = IS_SESSION ? window.sessionStorage : window.localStorage;
                        if (!st) { return JSON.stringify({ ok: false, error: 'storage_unavailable' }); }
                        st.clear();
                        return JSON.stringify({ ok: true, type: IS_SESSION ? 'session' : 'local' });
                    } catch (e) {
                        return JSON.stringify({ ok: false, error: (e && e.message) ? String(e.message) : String(e) });
                    }
                })();
                """;
    }

    static String resourceCountScript() {
        return """
                (function () {
                    var cnt = 0;
                    try {
                        if (window.performance && window.performance.getEntriesByType) {
                            cnt = window.performance.getEntriesByType('resource').length;
                        }
                    } catch (ignored) {}
                    return JSON.stringify({
                        ok: true,
                        readyState: String(document && document.readyState ? document.readyState : ''),
                        resourceCount: cnt
                    });
                })();
                """;
    }

    static String toJsLiteral(Object value) {
        if (value == null) {
            return "null";
        }
        if ((value instanceof List<?> list) && list.isEmpty()) {
            return "[]";
        }
        if ((value instanceof JsonObject obj) && obj.isEmpty()) {
            return "{}";
        }
        String json = JsonUtil.GSON.toJson(value);
        if ((json.indexOf('\u2028') >= 0) || (json.indexOf('\u2029') >= 0)) {
            json = json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        }
        return json;
    }
}
