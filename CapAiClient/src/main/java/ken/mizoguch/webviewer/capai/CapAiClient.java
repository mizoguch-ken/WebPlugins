package ken.mizoguch.webviewer.capai;

import ken.mizoguch.webviewer.capai.common.LinkBoxClientPlugin;

/**
 * CapAi client plug-in exposed to the page under {@code "capaiclient"}.
 *
 * <p>The default client is available directly on {@code capaiclient}, and additional independent
 * LinkBox client instances can be created via {@code capaiclient.create(id)} /
 * {@code capaiclient.create()}.
 *
 * @author mizoguch-ken
 */
public class CapAiClient extends LinkBoxClientPlugin {

    private static final String FUNCTION_NAME = "capaiclient";

    /**
     * show the licenses of the libraries the plug-in ships with
     */
    @Override
    public void licenses() {
        new Licenses().show(this);
    }

    @Override
    public String functionName() {
        return FUNCTION_NAME;
    }

    @Override
    public Object jsApi() {
        return buildJsApi(this::licenses);
    }
}
