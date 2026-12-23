package works.weave.socks.orders.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;

@ConfigurationProperties
public class OrdersConfigurationProperties {
    private String domain = "";

    public URI getPaymentUri() {
        return new ServiceUri(new Hostname("payment"), new Domain(domain), "/paymentAuth").toUri();
    }

    /** Payment refunds for cancelled orders, see payment POST /paymentRefund. */
    public URI getPaymentRefundUri() {
        return new ServiceUri(new Hostname("payment"), new Domain(domain), "/paymentRefund").toUri();
    }

    public URI getShippingUri() {
        return new ServiceUri(new Hostname("shipping"), new Domain(domain), "/shipping").toUri();
    }

    /** Catalogue stock reservation (internal), see catalogue POST /stock/reserve. */
    public URI getStockReserveUri() {
        return new ServiceUri(new Hostname("catalogue"), new Domain(domain), "/stock/reserve").toUri();
    }

    /** Catalogue stock release (internal), see catalogue POST /stock/release. */
    public URI getStockReleaseUri() {
        return new ServiceUri(new Hostname("catalogue"), new Domain(domain), "/stock/release").toUri();
    }

    /** Catalogue restock of returned socks (internal, once per restockId), see catalogue POST /stock/restock. */
    public URI getStockRestockUri() {
        return new ServiceUri(new Hostname("catalogue"), new Domain(domain), "/stock/restock").toUri();
    }

    /**
     * One sock in the catalogue, see catalogue GET /catalogue/{id}. The id must already be checked as safe for a
     * path segment (CatalogueService does).
     */
    public URI getCatalogueItemUri(String id) {
        return new ServiceUri(new Hostname("catalogue"), new Domain(domain), "/catalogue/" + id).toUri();
    }

    public void setDomain(String domain) {
        this.domain = domain;
    }

    private class Hostname {
        private final String hostname;

        private Hostname(String hostname) {
            this.hostname = hostname;
        }

        @Override
        public String toString() {
            if (hostname != null && !hostname.equals("")) {
                return hostname;
            } else {
                return "";
            }
        }
    }

    private class Domain {
        private final String domain;

        private Domain(String domain) {
            this.domain = domain;
        }

        @Override
        public String toString() {
            if (domain != null && !domain.equals("")) {
                return "." + domain;
            } else {
                return "";
            }
        }
    }

    private class ServiceUri {
        private final Hostname hostname;
        private final Domain domain;
        private final String endpoint;

        private ServiceUri(Hostname hostname, Domain domain, String endpoint) {
            this.hostname = hostname;
            this.domain = domain;
            this.endpoint = endpoint;
        }

        public URI toUri() {
            return URI.create(wrapHTTP(hostname.toString() + domain.toString()) + endpoint);
        }

        private String wrapHTTP(String host) {
            return "http://" + host;
        }

        @Override
        public String toString() {
            return "ServiceUri{" +
                    "hostname=" + hostname +
                    ", domain=" + domain +
                    '}';
        }
    }
}
