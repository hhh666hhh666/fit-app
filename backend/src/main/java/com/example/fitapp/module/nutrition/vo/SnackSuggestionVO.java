package com.example.fitapp.module.nutrition.vo;

import com.example.fitapp.module.nutrition.entity.Food;

import java.math.BigDecimal;

/** 当前可记录的食物和最近一次记下的份量（ADR 0070）。 */
public record SnackSuggestionVO(Food food, BigDecimal grams, String portionUnit, BigDecimal portionGrams) {
}
