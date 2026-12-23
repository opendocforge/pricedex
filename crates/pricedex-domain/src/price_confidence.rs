//! À quel point une cote colle aux ventes : trois niveaux et la raison, d'après l'accord des prix connus.
//!
//! Les seuils viennent d'une mesure, que `pricedex-accuracy` (crate `pricedex-importer`) refait : la cote d'un
//! jour contre la moyenne des ventes des jours suivants. Du 19 au 23 décembre 2026, sur 7 636 cartes à 2 € et
//! plus, l'écart médian était de 12 % au niveau 3, 22 % au niveau 2 et 54 % au niveau 1.

/// Sous ce prix (centimes), l'écart se compte en centimes : aucun niveau n'a de sens.
const MIN_CENTS: i64 = 50;
/// Écart entre la tendance et les moyennes des ventes sur 7 et 30 jours : accord net, puis simple désaccord.
const SPREAD_HIGH: f64 = 1.25;
const SPREAD_MAX: f64 = 1.5;
/// Cote rapportée à l'annonce la moins chère. Sous 1 (à un cheveu près), rien n'est en vente à ce prix.
const OFFER_MIN: f64 = 0.95;
const OFFER_HIGH: f64 = 2.5;
const OFFER_MAX: f64 = 6.0;
/// Écart avec le prix du marché américain pour qu'il confirme la cote.
const US_HIGH: f64 = 2.0;

/// Prix connus d'un produit, en centimes d'euro.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct KnownPrices {
    pub trend: i64,
    pub low: Option<i64>,
    pub avg7: Option<i64>,
    pub avg30: Option<i64>,
    pub us: Option<i64>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum PriceConfidence {
    /// Annonces, ventes et marché américain s'accordent.
    Confirmed,
    /// Les prix connus s'accordent à peu près.
    Plausible,
    /// Aucune vente publiée (scellés) : la cote suit les annonces.
    OffersOnly,
    /// Bien confirmée, mais relevée il y a plus d'une semaine.
    Old,
    /// La tendance et les moyennes des ventes se contredisent.
    SalesDisagree,
    /// Les annonces sont très loin de la cote.
    OffersDisagree,
    /// Tendance du jour aberrante, remplacée par la médiane des autres prix.
    Estimated,
    /// Prix du marché américain converti.
    UsMarket,
    /// Annonce la moins chère, sans cote.
    AskingPrice,
}

impl PriceConfidence {
    const ALL: [Self; 9] = [
        Self::Confirmed, Self::Plausible, Self::OffersOnly, Self::Old, Self::SalesDisagree, Self::OffersDisagree,
        Self::Estimated, Self::UsMarket, Self::AskingPrice,
    ];

    /// Niveau d'une tendance Cardmarket ; `None` pour une carte à quelques centimes.
    pub fn of_trend(known: &KnownPrices) -> Option<Self> {
        let trend = known.trend;
        if trend < MIN_CENTS {
            return None;
        }
        let positive = |cents: Option<i64>| cents.filter(|c| *c > 0);
        let offer = positive(known.low).map(|low| trend as f64 / low as f64);
        let offers_within = |max: f64| offer.is_some_and(|ratio| (OFFER_MIN..=max).contains(&ratio));
        let sales: Vec<i64> = [known.avg7, known.avg30].into_iter().filter_map(positive).collect();
        if sales.is_empty() {
            return Some(if offers_within(OFFER_HIGH) { Self::OffersOnly } else { Self::OffersDisagree });
        }
        let (high, low) = sales.iter().fold((trend, trend), |(h, l), c| (h.max(*c), l.min(*c)));
        let spread = high as f64 / low as f64;
        let us_agrees = positive(known.us).is_some_and(|us| trend.max(us) as f64 / trend.min(us) as f64 <= US_HIGH);
        Some(if spread > SPREAD_MAX {
            Self::SalesDisagree
        } else if !offers_within(OFFER_MAX) {
            Self::OffersDisagree
        } else if spread <= SPREAD_HIGH && offers_within(OFFER_HIGH) && us_agrees {
            Self::Confirmed
        } else {
            Self::Plausible
        })
    }

    /// Le même jugement pour un prix qui n'est pas une tendance Cardmarket.
    pub fn of_other(self, cents: i64) -> Option<Self> {
        (cents >= MIN_CENTS).then_some(self)
    }

    /// 3 : fiable, 2 : correcte, 1 : fragile.
    pub fn level(self) -> u8 {
        match self {
            Self::Confirmed => 3,
            Self::Plausible | Self::OffersOnly | Self::Old => 2,
            _ => 1,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Confirmed => "confirmed",
            Self::Plausible => "plausible",
            Self::OffersOnly => "offers_only",
            Self::Old => "old",
            Self::SalesDisagree => "sales_disagree",
            Self::OffersDisagree => "offers_disagree",
            Self::Estimated => "estimated",
            Self::UsMarket => "us_market",
            Self::AskingPrice => "asking_price",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|c| c.as_str() == code)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn known(trend: i64, low: i64, avg7: i64, avg30: i64, us: i64) -> KnownPrices {
        KnownPrices { trend, low: Some(low), avg7: Some(avg7), avg30: Some(avg30), us: Some(us) }
    }

    #[test]
    fn prices_that_agree_make_a_quote_reliable() {
        // Mew R/128 (30 ans), 23 décembre 2026.
        let mew = known(261_914, 240_000, 272_488, 277_746, 351_837);
        assert_eq!(PriceConfidence::of_trend(&mew), Some(PriceConfidence::Confirmed));
        // Sans le marché américain pour confirmer, ou s'il dit autre chose : un cran de moins.
        for us in [None, Some(900_000)] {
            assert_eq!(PriceConfidence::of_trend(&KnownPrices { us, ..mew }), Some(PriceConfidence::Plausible));
        }
    }

    #[test]
    fn prices_that_disagree_make_it_fragile() {
        // Une annonce dix fois sous la cote.
        assert_eq!(PriceConfidence::of_trend(&known(1_000, 100, 1_000, 1_000, 1_000)), Some(PriceConfidence::OffersDisagree));
        assert_eq!(PriceConfidence::of_trend(&known(1_000, 800, 1_600, 1_000, 1_000)), Some(PriceConfidence::SalesDisagree));
        // Rien n'est en vente à ce prix.
        assert_eq!(PriceConfidence::of_trend(&known(1_000, 1_500, 1_000, 1_000, 1_000)), Some(PriceConfidence::OffersDisagree));
        assert_eq!(PriceConfidence::of_trend(&KnownPrices { low: None, ..known(1_000, 0, 1_000, 1_000, 1_000) }), Some(PriceConfidence::OffersDisagree));
    }

    #[test]
    fn a_sealed_product_has_only_its_offers() {
        let sealed = |low| KnownPrices { trend: 4_649, low: Some(low), us: Some(8_600), ..Default::default() };
        assert_eq!(PriceConfidence::of_trend(&sealed(4_195)), Some(PriceConfidence::OffersOnly));
        assert_eq!(PriceConfidence::of_trend(&sealed(500)), Some(PriceConfidence::OffersDisagree));
    }

    #[test]
    fn a_few_cents_have_no_level() {
        assert_eq!(PriceConfidence::of_trend(&known(17, 2, 17, 17, 18)), None);
        assert_eq!(PriceConfidence::UsMarket.of_other(17), None);
        assert_eq!(PriceConfidence::UsMarket.of_other(1_700).map(PriceConfidence::level), Some(1));
    }

    #[test]
    fn codes_round_trip() {
        for c in PriceConfidence::ALL {
            assert_eq!(PriceConfidence::from_str_code(c.as_str()), Some(c));
        }
    }
}
