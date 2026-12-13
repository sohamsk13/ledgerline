-- A reversal is a new transfer in the opposite direction, not an edit of the original: the original
-- keeps its entries and amounts, is marked REVERSED, and points at the transfer that reversed it.
ALTER TABLE transfers ADD COLUMN reversed_by UUID;
