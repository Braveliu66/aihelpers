use crate::browse::Browse;
use axum::{body::Bytes, http::StatusCode};
use serde_json::Value;
use sqlx::PgPool;
use uuid::Uuid;

const ERROR: StatusCode = StatusCode::INTERNAL_SERVER_ERROR;

// The authorization query supplies the ordered set of immutable public versions.
// Only the explicit projection below enters Redis. Reactions, ownership, seller
// identity, availability and access decisions are reloaded for every request.
pub(crate) enum Cards {
    Shares,
    Experience,
    Market,
}

impl Cards {
    fn projection(&self) -> &'static str {
        match self {
            Self::Shares => "SELECT jsonb_build_object('tab',p.tab,'category',p.category,'title',p.title,
                'cents',p.cents,'priceType',p.price_type,'tried',p.tried)
              FROM unnest($1::uuid[]) WITH ORDINALITY v(id,n)
              JOIN sharing.post p ON p.card_version=v.id AND NOT p.hidden ORDER BY n",
            Self::Experience => "SELECT jsonb_build_object('title',s.title,'body',left(s.body,130),
                'categories',ARRAY(SELECT category FROM experience.post_category WHERE version=s.id ORDER BY category),
                'photos',ARRAY(SELECT id FROM experience.photo WHERE version=s.id ORDER BY position))
              FROM unnest($1::uuid[]) WITH ORDINALITY v(id,n)
              JOIN experience.post_version s ON s.id=v.id AND s.state='published'
              JOIN experience.post p ON p.id=s.post AND NOT p.hidden AND p.campus_wide ORDER BY n",
            Self::Market => "SELECT jsonb_build_object('title',i.title,'price',i.price,'category',i.category,
                'condition',i.condition,'description',i.description,'place',i.place)
              FROM unnest($1::uuid[]) WITH ORDINALITY v(id,n)
              JOIN market.item i ON i.id=v.id AND NOT i.hidden ORDER BY n",
        }
    }

    pub(crate) async fn fill(
        &self,
        db: &PgPool,
        cache: Option<&Browse>,
        items: &mut [Value],
    ) -> Result<(), StatusCode> {
        let versions: Vec<Uuid> = items
            .iter()
            .filter_map(|item| item["_card"].as_str())
            .map(Uuid::parse_str)
            .collect::<Result<_, _>>()
            .map_err(|_| ERROR)?;
        if versions.is_empty() {
            return Ok(());
        }
        let projection = self.projection();
        let load = async {
            let rows: Vec<Value> = sqlx::query_scalar(projection)
                .bind(&versions)
                .fetch_all(db)
                .await
                .map_err(|_| ERROR)?;
            if rows.len() != versions.len() {
                return Err(StatusCode::CONFLICT);
            }
            Ok((
                Bytes::from(serde_json::to_vec(&rows).map_err(|_| ERROR)?),
                i64::MAX,
            ))
        };
        let bytes = match cache {
            Some(cache) => {
                cache
                    .page(format!("{projection}:{versions:?}"), load)
                    .await?
            }
            None => load.await?.0,
        };
        let cards: Vec<serde_json::Map<String, Value>> =
            serde_json::from_slice(&bytes).map_err(|_| ERROR)?;
        if cards.len() != versions.len() {
            return Err(ERROR);
        }
        for (item, card) in items
            .iter_mut()
            .filter(|item| item["_card"].is_string())
            .zip(cards)
        {
            let row = item.as_object_mut().ok_or(ERROR)?;
            row.remove("_card");
            row.extend(card);
        }
        Ok(())
    }
}
