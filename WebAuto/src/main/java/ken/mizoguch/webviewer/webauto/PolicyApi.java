package ken.mizoguch.webviewer.webauto;

/**
 * Public JavaScript sub-facade ({@code webauto.policy()}) inspecting and updating security,
 * domain allow/block lists, password redaction, and execution limit policies.
 */
public final class PolicyApi {

    private final WebAuto owner_;
    private final WebAutoPolicy policy_;

    PolicyApi(WebAuto owner, WebAutoPolicy policy) {
        owner_ = owner;
        policy_ = policy;
    }

    public String get() {
        return policy_.toJson();
    }

    public String set(String configJson) {
        try {
            return policy_.updateFromJson(configJson);
        } catch (RuntimeException ex) {
            owner_.logException(ex);
            return null;
        }
    }

    public String reset() {
        policy_.reset();
        return policy_.toJson();
    }
}
