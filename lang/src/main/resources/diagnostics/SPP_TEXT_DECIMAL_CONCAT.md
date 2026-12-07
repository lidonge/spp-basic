# SPP_TEXT_DECIMAL_CONCAT

Format amounts for display in APP, not with String `+`.

`text + amount` converts the number as Java does: `BigDecimal.toString`. It keeps the scale (`1.50`) but can print exponent notation for very small or scaled values (`1E-7`, `1E+3`). Business keys built from integers are fine. For text people read, bind the amount to a named placeholder of an APP `format` declaration.
