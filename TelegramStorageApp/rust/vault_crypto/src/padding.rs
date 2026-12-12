//! Size-bucket and Padmé proportional padding calculations matching `VaultPadding`.

const KIB: u64 = 1024;
const MIB: u64 = 1024 * 1024;

/// Computes the padded target length (>= `plain_size`) hiding exact file lengths from Telegram.
/// Uses fixed coarse buckets up to 256 MiB and Padmé proportional bucketing (> 256 MiB, <= 12% overhead).
pub fn padded_target_size(plain_size: u64) -> u64 {
    if plain_size == 0 {
        return 64 * KIB;
    }
    if plain_size > 256 * MIB {
        return padme_size(plain_size);
    }
    let bucket = if plain_size <= MIB {
        64 * KIB
    } else if plain_size <= 16 * MIB {
        256 * KIB
    } else if plain_size <= 64 * MIB {
        MIB
    } else {
        4 * MIB
    };
    let rem = plain_size % bucket;
    if rem == 0 {
        return plain_size;
    }
    plain_size.saturating_add(bucket - rem)
}

/// Padmé (PETS 2019): rounds `length` up by clearing the lowest `e - s` bits,
/// where `e = floor(log2(length))` and `s = floor(log2(e)) + 1`.
pub fn padme_size(length: u64) -> u64 {
    if length <= 1 {
        return length;
    }
    let e = 63 - length.leading_zeros();
    let s = (63 - (e as u64).leading_zeros()) + 1;
    if e <= s {
        return length;
    }
    let last_bits = e - s;
    let bit_mask = (1u64 << last_bits) - 1;
    if (length & bit_mask) == 0 {
        return length;
    }
    match length.checked_add(bit_mask) {
        Some(sum) => sum & !bit_mask,
        None => length,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn coarse_and_padme_buckets_match_bounds() {
        assert_eq!(padded_target_size(0), 64 * KIB);
        assert_eq!(padded_target_size(1), 64 * KIB);
        assert_eq!(padded_target_size(2 * MIB + 1), 2 * MIB + 256 * KIB);
        let large = 300 * MIB + 12345;
        let padded = padded_target_size(large);
        assert!(padded >= large);
        assert!((padded - large) * 100 <= large * 12);
    }
}
