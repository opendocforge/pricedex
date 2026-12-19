use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chrono::{DateTime, Utc};
use pricedex_domain::{CardCondition, CardFinish, CardLanguage, Currency, GradedInfo, ItemKind};
use serde::{Deserialize, Serialize};
use thiserror::Error;
use uuid::Uuid;

#[derive(Debug, Error)]
pub enum TradeError {
    #[error("invalid QR trade payload: {0}")]
    InvalidQrPayload(String),
    #[error("cannot modify a finalized trade session")]
    AlreadyFinalized,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TradeSide {
    Mine,
    Partner,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TradeLineItem {
    pub id: String,
    pub side: TradeSide,
    pub item_kind: ItemKind,
    pub catalog_id: String,
    pub display_name: String,
    pub language: CardLanguage,
    pub finish: CardFinish,
    pub condition: CardCondition,
    pub graded: Option<GradedInfo>,
    pub quantity: u32,
    pub unit_value_cents: i64,
}

impl TradeLineItem {
    pub fn total_value_cents(&self) -> i64 {
        self.unit_value_cents * self.quantity as i64
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum FairnessVerdict {
    /// Within +/- 5% of total value.
    Balanced,
    /// Favors me by > 5%.
    FavorsMine,
    /// Favors partner by > 5%.
    FavorsPartner,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TradeBalance {
    pub currency: Currency,
    pub my_total_cents: i64,
    pub partner_total_cents: i64,
    /// Positive means partner gives more value than me (in my favor).
    pub delta_for_me_cents: i64,
    pub imbalance_percent: f32,
    pub verdict: FairnessVerdict,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TradeSession {
    pub id: String,
    pub room_code: String,
    pub currency: Currency,
    pub items: Vec<TradeLineItem>,
    pub finalized: bool,
    pub created_at: DateTime<Utc>,
}

impl TradeSession {
    pub fn new(currency: Currency) -> Self {
        let id = Uuid::new_v4().to_string();
        let room_code = format!("PDX-{}", id[..6].to_ascii_uppercase());
        Self {
            id,
            room_code,
            currency,
            items: Vec::new(),
            finalized: false,
            created_at: Utc::now(),
        }
    }

    pub fn add_item(&mut self, item: TradeLineItem) -> Result<(), TradeError> {
        if self.finalized {
            return Err(TradeError::AlreadyFinalized);
        }
        self.items.push(item);
        Ok(())
    }

    pub fn remove_item(&mut self, item_id: &str) -> Result<bool, TradeError> {
        if self.finalized {
            return Err(TradeError::AlreadyFinalized);
        }
        let before = self.items.len();
        self.items.retain(|i| i.id != item_id);
        Ok(self.items.len() != before)
    }

    pub fn compute_balance(&self) -> TradeBalance {
        let my_total_cents: i64 = self
            .items
            .iter()
            .filter(|i| i.side == TradeSide::Mine)
            .map(TradeLineItem::total_value_cents)
            .sum();

        let partner_total_cents: i64 = self
            .items
            .iter()
            .filter(|i| i.side == TradeSide::Partner)
            .map(TradeLineItem::total_value_cents)
            .sum();

        let delta_for_me_cents = partner_total_cents - my_total_cents;
        let max_side = my_total_cents.max(partner_total_cents);
        let imbalance_percent = if max_side == 0 {
            0.0
        } else {
            (delta_for_me_cents.abs() as f32 / max_side as f32) * 100.0
        };

        let verdict = if imbalance_percent <= 5.0 {
            FairnessVerdict::Balanced
        } else if delta_for_me_cents > 0 {
            FairnessVerdict::FavorsMine
        } else {
            FairnessVerdict::FavorsPartner
        };

        TradeBalance {
            currency: self.currency,
            my_total_cents,
            partner_total_cents,
            delta_for_me_cents,
            imbalance_percent,
            verdict,
        }
    }

    /// Encodes the trade session into a compact `pricedex://trade/<b64>` URI for offline QR sharing.
    pub fn to_qr_uri(&self) -> Result<String, TradeError> {
        let json = serde_json::to_vec(self)
            .map_err(|e| TradeError::InvalidQrPayload(e.to_string()))?;
        let encoded = URL_SAFE_NO_PAD.encode(json);
        Ok(format!("pricedex://trade/{encoded}"))
    }

    /// La même table vue depuis le téléphone de l'autre : ce que l'un donne, l'autre le reçoit.
    pub fn mirrored(mut self) -> Self {
        for item in &mut self.items {
            item.side = match item.side {
                TradeSide::Mine => TradeSide::Partner,
                TradeSide::Partner => TradeSide::Mine,
            };
        }
        self
    }

    /// Decodes a partner's `pricedex://trade/<b64>` QR code offline.
    pub fn from_qr_uri(uri: &str) -> Result<Self, TradeError> {
        let payload = uri
            .strip_prefix("pricedex://trade/")
            .ok_or_else(|| TradeError::InvalidQrPayload("missing pricedex://trade/ prefix".into()))?;
        let bytes = URL_SAFE_NO_PAD
            .decode(payload)
            .map_err(|e| TradeError::InvalidQrPayload(e.to_string()))?;
        serde_json::from_slice(&bytes)
            .map_err(|e| TradeError::InvalidQrPayload(e.to_string()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trade_balance_and_offline_qr_roundtrip() {
        let mut session = TradeSession::new(Currency::Eur);
        session
            .add_item(TradeLineItem {
                id: "1".into(),
                side: TradeSide::Mine,
                item_kind: ItemKind::Card,
                catalog_id: "pkmn-sv3pt5-199".into(),
                display_name: "Dracaufeu ex 199/165".into(),
                language: CardLanguage::Fr,
                finish: CardFinish::AltArt,
                condition: CardCondition::NM,
                graded: None,
                quantity: 1,
                unit_value_cents: 19800,
            })
            .unwrap();

        session
            .add_item(TradeLineItem {
                id: "2".into(),
                side: TradeSide::Partner,
                item_kind: ItemKind::Sealed,
                catalog_id: "sealed-sv3pt5-etb-fr".into(),
                display_name: "ETB 151 FR".into(),
                language: CardLanguage::Fr,
                finish: CardFinish::Normal,
                condition: CardCondition::NM,
                graded: None,
                quantity: 1,
                unit_value_cents: 13200,
            })
            .unwrap();

        session
            .add_item(TradeLineItem {
                id: "3".into(),
                side: TradeSide::Partner,
                item_kind: ItemKind::Card,
                catalog_id: "pkmn-sv3pt5-198".into(),
                display_name: "Florizarre ex 198/165".into(),
                language: CardLanguage::Fr,
                finish: CardFinish::AltArt,
                condition: CardCondition::NM,
                graded: None,
                quantity: 1,
                unit_value_cents: 6400,
            })
            .unwrap();

        let balance = session.compute_balance();
        assert_eq!(balance.my_total_cents, 19800);
        assert_eq!(balance.partner_total_cents, 19600);
        assert_eq!(balance.verdict, FairnessVerdict::Balanced);

        let qr = session.to_qr_uri().unwrap();
        assert!(qr.starts_with("pricedex://trade/"));
        let decoded = TradeSession::from_qr_uri(&qr).unwrap();
        assert_eq!(decoded.room_code, session.room_code);
        assert_eq!(decoded.items.len(), 3);
    }

    #[test]
    fn scanning_a_partner_qr_swaps_the_sides() {
        let mut session = TradeSession::new(Currency::Eur);
        session
            .add_item(TradeLineItem {
                id: "1".into(),
                side: TradeSide::Mine,
                item_kind: ItemKind::Card,
                catalog_id: "pkmn-sv3pt5-199".into(),
                display_name: "Dracaufeu ex".into(),
                language: CardLanguage::Fr,
                finish: CardFinish::AltArt,
                condition: CardCondition::NM,
                graded: None,
                quantity: 1,
                unit_value_cents: 19800,
            })
            .unwrap();
        let theirs = TradeSession::from_qr_uri(&session.to_qr_uri().unwrap()).unwrap().mirrored();
        assert_eq!(theirs.items[0].side, TradeSide::Partner);
        let balance = theirs.compute_balance();
        assert_eq!(balance.partner_total_cents, 19800);
        assert_eq!(balance.my_total_cents, 0);
    }
}
