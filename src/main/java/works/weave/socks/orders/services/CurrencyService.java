package works.weave.socks.orders.services;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The shop's currencies and their fixed exchange rates (configured, not fetched). Prices are stored in USD; an
 * amount is shown and charged in another currency as round(usd x rate, 2), half up. The front-end converts with the
 * same rule and the same rates (GET /currencies), so a price is the same everywhere.
 * <p>
 * Rates may have at most 6 decimal places, which keeps the front-end's integer arithmetic exact.
 */
@Service
public class CurrencyService {
    public static final String USD = "USD";

    private static final Map<String, String> SYMBOLS;

    static {
        Map<String, String> symbols = new LinkedHashMap<>();
        symbols.put("USD", "$");
        symbols.put("EUR", "\u20ac");
        symbols.put("GBP", "\u00a3");
        symbols.put("INR", "\u20b9");
        SYMBOLS = Collections.unmodifiableMap(symbols);
    }

    private final Map<String, BigDecimal> rates = new LinkedHashMap<>();

    @Autowired
    public CurrencyService(@Value("${orders.currency.rates.EUR:0.92}") String eur,
                           @Value("${orders.currency.rates.GBP:0.79}") String gbp,
                           @Value("${orders.currency.rates.INR:83.00}") String inr) {
        rates.put(USD, BigDecimal.ONE);
        rates.put("EUR", parseRate("EUR", eur));
        rates.put("GBP", parseRate("GBP", gbp));
        rates.put("INR", parseRate("INR", inr));
    }

    /** The default rates, for tests and for code paths that have no Spring context. */
    public static CurrencyService defaults() {
        return new CurrencyService("0.92", "0.79", "83.00");
    }

    private static BigDecimal parseRate(String code, String raw) {
        BigDecimal rate;
        try {
            rate = new BigDecimal(raw.trim());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Exchange rate for " + code + " is not a number: " + raw);
        }
        if (rate.signum() <= 0 || rate.stripTrailingZeros().scale() > 6) {
            throw new IllegalArgumentException("Exchange rate for " + code
                    + " must be above 0 with at most 6 decimal places: " + raw);
        }
        return rate;
    }

    /** The currency to use: USD when none is given; an unsupported one is refused (400). */
    public String normalise(String code) {
        if (code == null || code.trim().isEmpty()) {
            return USD;
        }
        String upper = code.trim().toUpperCase(Locale.ROOT);
        if (!rates.containsKey(upper)) {
            throw new UnsupportedCurrencyException("Unsupported currency. Choose one of " + rates.keySet() + ".");
        }
        return upper;
    }

    /** Units of the currency per US dollar. */
    public BigDecimal rate(String code) {
        return rates.get(normalise(code));
    }

    public String symbol(String code) {
        return SYMBOLS.get(normalise(code));
    }

    /** A USD amount in the currency: round(usd x rate, 2), half up. */
    public BigDecimal convert(BigDecimal usd, String code) {
        return usd.setScale(2, RoundingMode.HALF_UP).multiply(rate(code)).setScale(2, RoundingMode.HALF_UP);
    }

    /** "€23.00" */
    public String format(BigDecimal amount, String code) {
        return symbol(code) + amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** What GET /currencies returns: the default and each currency's code, symbol and rate. */
    public Map<String, Object> describe() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> entry : rates.entrySet()) {
            Map<String, Object> currency = new LinkedHashMap<>();
            currency.put("code", entry.getKey());
            currency.put("symbol", SYMBOLS.get(entry.getKey()));
            currency.put("rate", entry.getValue().stripTrailingZeros().toPlainString());
            list.add(currency);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("default", USD);
        result.put("currencies", list);
        return result;
    }
}
