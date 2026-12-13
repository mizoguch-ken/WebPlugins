/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package ken.mizoguch.webviewer.plugin.kit;

import java.util.regex.Pattern;

/**
 * Validates JavaScript callback function names passed from a page to a plug-in.
 *
 * <p>Checks ASCII identifier and dotted property-path syntax only (rejecting calls, quotes,
 * operators, semicolons, whitespace, etc.) to prevent script injection when building invocations;
 * it does not evaluate whether an existing global property (such as {@code window.alert}) is
 * semantically safe to call.
 *
 * @author mizoguch-ken
 */
public final class ScriptFunction {

    /**
     * a name of function of the javascript of the page : an identifier, and the identifiers of
     * the objects it is a member of
     */
    private static final Pattern IDENTIFIER = Pattern.compile(
            "[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*");

    /**
     * Checks whether {@code name} is a syntactically valid ASCII JavaScript identifier or
     * dotted property path (not whether the target function on the page is safe to invoke).
     *
     * @param name name of the function given by the page
     * @return {@code true} when {@code name} matches the identifier / dotted-path syntax
     */
    public static boolean isValid(String name) {
        return (name != null) && IDENTIFIER.matcher(name).matches();
    }

    private ScriptFunction() {
    }
}
