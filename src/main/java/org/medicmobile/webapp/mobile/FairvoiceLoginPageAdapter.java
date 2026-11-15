package org.medicmobile.webapp.mobile;

import android.net.Uri;
import org.json.JSONObject;

/** Origin-restricted page detection and scripts for one routed login backend. */
final class FairvoiceLoginPageAdapter {
	enum Page { CHT_LOGIN, CHT_RETURN, CHT_CALLBACK, PROVIDER_CALLBACK, RAUTHY, SMS, OTHER }
	private final LoginRouting.Backend backend;
	FairvoiceLoginPageAdapter(LoginRouting.Backend backend) { this.backend = backend; }
	static final String LOGIN_PROBE = "(function(){return " +
		"document.querySelector('form#form[action=\"/medic/login\"] button#login-sso')" +
		"&&document.querySelector('input#user[name=\"user\"]')?'login':''})()";
	static final String RETURN_PROBE = "(function(){return " +
		"document.querySelector('app-root > div.app-root.bootstrapped')" +
		"&&!document.querySelector('#login-sso')?'complete':''})()";
	static final String CLICK_SSO = "(function(){var button=" +
		"document.querySelector('form#form[action=\"/medic/login\"] button#login-sso');" +
		"if(!button)return 'missing';button.click();return 'clicked'})()";

	String smsProbe() {
		return "(function(){if(document.querySelector('p.error')" +
			"&&document.querySelector('input[name=\"otp\"]'))return 'error';" +
			"var code=" + smsForm("login/verify") + ",phone=" + smsForm("login/start") + ";" +
			"if(code&&code.querySelector('input[name=\"otp\"]'))return 'code';" +
			"return phone&&phone.querySelector('input[name=\"identity\"]')?'phone':''})()";
	}

	private String smsForm(String route) {
		return "Array.prototype.filter.call(document.forms,function(f){return f.getAttribute('action')===" +
			JSONObject.quote(backend.smsPath(route)) + "})[0]";
	}

	/** Both detection and execution require exactly one visible, enabled provider. */
	String providerScript(boolean click) {
		String label = JSONObject.quote(backend.provider == null ? "" : backend.provider)
			.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
		return "(function(){var expected=" + label + ";" +
			"function norm(s){return s.replace(/\\s+/g,' ').trim();}" +
			"var buttons=document.querySelectorAll('button[type=\"button\"]');var matches=[];" +
			"for(var i=0;i<buttons.length;i++){var b=buttons[i];" +
			"var label=norm(b.getAttribute('name')||b.getAttribute('aria-label')||b.textContent||'');" +
			"if(label.indexOf('Login: ')==0)label=label.substring(7);" +
			"if(norm(label)==norm(expected)&&!b.matches(':disabled')&&b.getAttribute('aria-disabled')!='true'" +
			"&&b.getClientRects().length&&getComputedStyle(b).visibility=='visible'&&getComputedStyle(b).opacity!='0')matches.push(b);}" +
			"if(matches.length!=1)return 'missing';" +
			(click ? "matches[0].click();return 'clicked'})()" : "return 'rauthy'})()");
	}

	String fillAndSubmit(String action, String name, String value) {
		return "(function(){var form=" + smsForm(action) + ";" +
			"var input=form&&form.querySelector('input[name=\"" + name + "\"]');" +
			"var button=form&&form.querySelector('button[type=\"submit\"]');" +
			"if(!input||!button)return 'missing';" +
			"input.value=" + JSONObject.quote(value)
				.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ";" +
			"input.dispatchEvent(new Event('input',{bubbles:true}));" +
			"input.dispatchEvent(new Event('change',{bubbles:true}));" +
			"button.click();return 'submitted'})()";
	}

	Page pageFor(String url) {
		if (url == null) { return Page.OTHER; }
		Uri uri = Uri.parse(url);
		if (!"https".equals(uri.getScheme()) || uri.getPort() != -1) { return Page.OTHER; }
		String path = uri.getPath();
		if (LoginRouting.hasOrigin(url, backend.origin)) {
			if (backend.loginPath.equals(path)) { return Page.CHT_LOGIN; }
			if ("/".equals(path)) { return Page.CHT_RETURN; }
			if ("/medic/login/oidc".equals(path)) { return Page.CHT_CALLBACK; }
		} else if (LoginRouting.hasOrigin(url, backend.authOrigin)) {
			if ("/auth/v1/oidc/authorize".equals(path)) { return Page.RAUTHY; }
			if ("/auth/v1/providers/callback".equals(path)) { return Page.PROVIDER_CALLBACK; }
		} else if (LoginRouting.hasOrigin(url, backend.smsOrigin)
			&& (backend.smsPath("authorize").equals(path) || backend.smsPath("login/start").equals(path)
				|| backend.smsPath("login/verify").equals(path))) {
			return Page.SMS;
		}
		return Page.OTHER;
	}

}
