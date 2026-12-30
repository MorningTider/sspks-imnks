package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.dto.NetworkCatalog;
import com.morningtider.spk.platform.dto.NetworkCatalog.Gateway;
import com.morningtider.spk.platform.dto.NetworkCatalog.Mirror;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 校验网络清单的完整表单。仓库、镜像和代理遵循各自的地址格式。
 */
final class NetworkCatalogPolicy {

    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern PORT = Pattern.compile("[1-9][0-9]{0,4}");

    private NetworkCatalogPolicy() {}

    private static boolean id(String value) {
        return value != null && ID.matcher(value).matches();
    }

    private static boolean domain(String value) {
        if (value == null ||
            value.length() > 253 ||
            value.endsWith(".local") ||
            value.endsWith(".localhost")) return false;
        int dot = value.lastIndexOf('.');
        if (dot <= 0 || dot + 1 == value.length() || value.charAt(dot + 1) < 'a') return false;
        for (String label : value.split("[.]", -1)) {
            if (!LABEL.matcher(label).matches()) return false;
        }
        return true;
    }

    private static boolean registry(String entry) {
        if (entry == null || entry.length() > 259) return false;
        int colon = entry.indexOf(':');
        if (colon < 0) return domain(entry);
        String port = entry.substring(colon + 1);
        return (PORT.matcher(port).matches() &&
            Integer.parseInt(port) <= 65535 &&
            domain(entry.substring(0, colon)));
    }

    private static boolean address(String url) {
        if (url == null || url.length() > 266) return false;
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            int port = uri.getPort();
            if (host == null ||
                host.length() > 253 ||
                port < 1 ||
                port > 65535 ||
                !url.equals("http://" + host + ":" + port)) return false;
            if (host.startsWith("[")) return host.matches("\\[[a-f0-9:]+\\]");
            if (host.matches("[0-9.]+")) {
                String[] octets = host.split("[.]", -1);
                if (octets.length != 4) return false;
                for (String value : octets) {
                    if (!value.matches("0|[1-9][0-9]{0,2}") ||
                        Integer.parseInt(value) > 255) return false;
                }
                return true;
            }
            for (String label : host.split("[.]", -1)) {
                if (!LABEL.matcher(label).matches()) return false;
            }
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean bounded(List<?> values) {
        return values != null && values.size() <= 128;
    }

    static void validate(NetworkCatalog catalog) {
        if (!catalog.managed() ||
            catalog.revision() < 0 ||
            !bounded(catalog.registries()) ||
            catalog.registries().isEmpty() ||
            !bounded(catalog.mirrors()) ||
            !bounded(catalog.proxies())) throw invalid();
        Set<String> registries = new HashSet<>();
        for (String host : catalog.registries()) {
            if (!registry(host) || !registries.add(host)) throw invalid();
        }
        Set<String> ids = new HashSet<>();
        Set<String> hosts = new HashSet<>();
        for (Mirror site : catalog.mirrors()) {
            if (site == null ||
                !id(site.id()) ||
                !ids.add(site.id()) ||
                !domain(site.host()) ||
                !hosts.add(site.host()) ||
                (site.authHost() != null && !domain(site.authHost())) ||
                (site.cdnHost() != null && !domain(site.cdnHost()))) throw invalid();
        }
        for (Mirror site : catalog.mirrors()) {
            if (site.fallbacks() == null || site.fallbacks().size() > 8) throw invalid();
            Set<String> selected = new HashSet<>();
            for (String id : site.fallbacks()) {
                if (!ids.contains(id) ||
                    site.id().equals(id) ||
                    !selected.add(id)) throw invalid();
            }
        }
        Set<String> proxies = new HashSet<>();
        for (Gateway proxy : catalog.proxies()) {
            if (proxy == null ||
                !id(proxy.id()) ||
                !proxies.add(proxy.id()) ||
                !address(proxy.url())) throw invalid();
        }
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.NETWORK_CATALOG_INVALID);
    }
}
