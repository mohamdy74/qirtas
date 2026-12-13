package com.qirtas.scanner.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.ui.ScannerViewModel

/**
 * Smart receipt mode (v1): the expense list. Each entry comes from
 * ReceiptParser (amount, date, store) and was confirmed by the user
 * on the document screen before saving — the parser never silently
 * invents a total.
 */
@Composable
fun ExpensesScreen(
    onBack: () -> Unit,
    viewModel: ScannerViewModel = viewModel()
) {
    val expenses by viewModel.expenses.collectAsState()
    LaunchedEffect(Unit) { viewModel.refreshExpenses() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.expenses_title),
            style = MaterialTheme.typography.titleLarge
        )
        if (expenses.isNotEmpty()) {
            // Never add unlike currencies into one misleading total.
            expenses.groupBy { it.currency.ifBlank { "EGP" } }
                .toSortedMap()
                .forEach { (currency, currencyExpenses) ->
                    Text(
                        text = stringResource(
                            R.string.expenses_total,
                            currencyExpenses.sumOf { it.amount },
                            currency
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
        }
        if (expenses.isEmpty()) {
            Text(stringResource(R.string.expenses_empty))
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(expenses) { expense ->
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = expense.storeName.ifBlank {
                                    stringResource(R.string.expense_unknown_store)
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = listOf(
                                    expense.date,
                                    "${expense.amount} ${expense.currency}"
                                ).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { viewModel.deleteExpense(expense) }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.delete_expense)
                            )
                        }
                    }
                }
            }
        }
        Button(onClick = onBack) { Text(stringResource(R.string.back)) }
    }
}
