//! Niveau de confiance d'une cote : ce que l'app affiche à côté du prix, et pourquoi.

use chrono::{DateTime, Duration, Utc};
use pricedex_domain::PriceConfidence;

use crate::{FfiPriceConfidence, PriceDexEngine};

/// Au-delà, l'app signale déjà un prix ancien.
const STALE_DAYS: i64 = 7;

impl PriceDexEngine {
    /// `recorded_at` : date de la cote affichée, `None` sans cote.
    pub(crate) fn price_confidence(
        &self,
        catalog_id: &str,
        recorded_at: Option<DateTime<Utc>>,
    ) -> Option<FfiPriceConfidence> {
        let recorded_at = recorded_at?;
        let known = self.db.price_confidence(catalog_id).ok().flatten()?;
        let stale = Utc::now() - recorded_at > Duration::days(STALE_DAYS);
        let shown = if stale && known == PriceConfidence::Confirmed { PriceConfidence::Old } else { known };
        Some(shown_confidence(shown, self.english()))
    }
}

/// Les écarts cités sont ceux que mesure `pricedex-accuracy` (voir [`PriceConfidence`]).
fn shown_confidence(confidence: PriceConfidence, english: bool) -> FfiPriceConfidence {
    use PriceConfidence as C;
    let level = confidence.level();
    let label = match (level, english) {
        (3, false) => "Cote fiable",
        (2, false) => "Cote correcte",
        (_, false) => "Cote fragile",
        (3, true) => "Reliable price",
        (2, true) => "Fairly reliable price",
        (_, true) => "Uncertain price",
    };
    let explanation = match (confidence, english) {
        (C::Confirmed, false) => {
            "Les annonces, les ventes des 30 derniers jours et le marché américain s'accordent. Une fois sur deux, \
             les ventes suivantes sont à moins de 13 % d'une cote comme celle-ci."
        }
        (C::Confirmed, true) => {
            "Listings, the last 30 days of sales and the US market agree. Half the time, the next sales land \
             within 13% of a price like this one."
        }
        (C::Plausible, false) => {
            "Les prix connus s'accordent à peu près. Une fois sur deux, les ventes suivantes sont à moins de 25 % \
             d'une cote comme celle-ci."
        }
        (C::Plausible, true) => {
            "The known prices roughly agree. Half the time, the next sales land within 25% of a price like this one."
        }
        (C::OffersOnly, false) => {
            "Cardmarket ne publie pas les ventes de ce produit : la cote suit les annonces, sans vente pour la \
             confirmer."
        }
        (C::OffersOnly, true) => {
            "Cardmarket doesn't publish sales for this product: the price follows listings, with no sale to \
             confirm it."
        }
        (C::Old, false) => "Cote bien confirmée, mais relevée il y a plus de 7 jours. Synchronise pour la rafraîchir.",
        (C::Old, true) => "Well confirmed, but recorded more than 7 days ago. Sync to refresh it.",
        (C::SalesDisagree, false) => {
            "La tendance et les ventes des 7 et 30 derniers jours se contredisent. Regarde les dernières ventes \
             avant d'acheter ou de vendre."
        }
        (C::SalesDisagree, true) => {
            "The trend and the last 7 and 30 days of sales disagree. Check recent sales before you buy or sell."
        }
        (C::OffersDisagree, false) => {
            "Les annonces sont très loin de cette cote. Regarde les dernières ventes avant d'acheter ou de vendre."
        }
        (C::OffersDisagree, true) => {
            "Current listings are far from this price. Check recent sales before you buy or sell."
        }
        (C::Estimated, false) => {
            "La tendance du jour est faussée par une vente atypique : cette cote est la médiane des autres prix \
             connus."
        }
        (C::Estimated, true) => {
            "An unusual sale skews today's trend: this price is the median of the other known prices."
        }
        (C::UsMarket, false) => {
            "Pas de cote en Europe : c'est le prix du marché américain, converti en euros. L'écart avec les ventes \
             européennes est souvent grand."
        }
        (C::UsMarket, true) => {
            "No European price: this is the US market price converted to euros. European sales are often quite \
             different."
        }
        (C::AskingPrice, false) => "Pas de vente connue : c'est l'annonce la moins chère.",
        (C::AskingPrice, true) => "No known sale: this is the cheapest listing.",
    };
    FfiPriceConfidence { level, label: label.into(), explanation: explanation.into() }
}

#[cfg(test)]
mod tests {
    use chrono::{Duration, Utc};

    use crate::PriceDexEngine;

    #[test]
    fn a_card_shows_how_far_its_price_can_be_trusted() {
        let engine = PriceDexEngine::new(":memory:".into()).unwrap();
        let id = engine.db.list_all_cards(1).unwrap()[0].id.clone();
        let apply = |days: i64, low: i64| {
            let feed = serde_json::json!({
                "version": 1, "generated_at": Utc::now() - Duration::days(days), "source": "test",
                "entries": [{"i": id, "l": low, "t": 3000, "a7": 3100, "a30": 2900, "u": 3300, "p": 7}],
            });
            engine.apply_price_feed_json(feed.to_string()).unwrap();
            engine.get_card_detail(id.clone()).unwrap().card.price_confidence.unwrap()
        };
        // Relevée il y a longtemps, elle perd un cran.
        assert_eq!(apply(20, 2000).level, 2);
        let reliable = apply(1, 2000);
        assert_eq!((reliable.level, reliable.label.as_str()), (3, "Cote fiable"));
        assert_eq!(apply(0, 100).label, "Cote fragile");
        engine.set_language("en".into());
        assert_eq!(engine.get_card_detail(id.clone()).unwrap().card.price_confidence.unwrap().label, "Uncertain price");
    }
}
