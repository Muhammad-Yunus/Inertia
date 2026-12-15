package com.inertia.ips.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inertia.ips.ui.theme.FluentTokens

@Composable
fun LoginScreen(
    isLoading: Boolean,
    errorMessage: String?,
    onLogin: (String, String) -> Unit,
    onRegister: (String, String, String) -> Unit,
) {
    var isRegisterMode by remember { mutableStateOf(false) }
    var fullName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("yunus@ips.local") }
    var password by remember { mutableStateOf("User123!") }
    var confirmPassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FluentTokens.WarmOffWhite)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White)
                .border(1.dp, FluentTokens.HairlineBorder, RoundedCornerShape(24.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(FluentTokens.LavenderSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Explore,
                        contentDescription = null,
                        tint = FluentTokens.BrandPurple,
                    )
                }
                Column {
                    Text(
                        text = "Inertia IPS",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = FluentTokens.TextPrimaryLight,
                    )
                    Text(
                        text = "Indoor Positioning & AR Field Terminal",
                        fontSize = 12.sp,
                        color = FluentTokens.TextSecondaryLight,
                    )
                }
            }

            // Sign In / Register Mode Switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(FluentTokens.WarmOffWhite)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(false to "Sign In", true to "Register").forEach { (reg, label) ->
                    val selected = isRegisterMode == reg
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) Color.White else Color.Transparent)
                            .clickable {
                                isRegisterMode = reg
                                localError = null
                                if (reg) {
                                    email = ""
                                    password = ""
                                    confirmPassword = ""
                                } else {
                                    email = "yunus@ips.local"
                                    password = "User123!"
                                    confirmPassword = ""
                                }
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) FluentTokens.BrandPurple else FluentTokens.TextSecondaryLight,
                        )
                    }
                }
            }

            if (isRegisterMode) {
                OutlinedTextField(
                    value = fullName,
                    onValueChange = { fullName = it },
                    label = { Text("Full Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("Account Email") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(if (isRegisterMode) "Password (min. 8 chars)" else "Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            if (isRegisterMode) {
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text("Confirm Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            val displayedError = localError ?: errorMessage
            if (!displayedError.isNullOrBlank()) {
                Text(
                    text = displayedError,
                    fontSize = 12.sp,
                    color = Color(0xFFB42318),
                    fontWeight = FontWeight.Medium,
                )
            }

            Button(
                onClick = {
                    localError = null
                    if (isRegisterMode) {
                        val trimmedName = fullName.trim()
                        val trimmedEmail = email.trim()
                        when {
                            trimmedName.isBlank() -> localError = "Full name is required"
                            !trimmedEmail.contains("@") -> localError = "Valid email address is required"
                            password.length < 8 -> localError = "Password must be at least 8 characters"
                            password != confirmPassword -> localError = "Password confirmation does not match"
                            else -> onRegister(trimmedName, trimmedEmail, password)
                        }
                    } else {
                        onLogin(email.trim(), password)
                    }
                },
                enabled = !isLoading,
                colors = ButtonDefaults.buttonColors(containerColor = FluentTokens.BrandPurple),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    text = when {
                        isLoading && isRegisterMode -> "Creating Account..."
                        isLoading -> "Authenticating..."
                        isRegisterMode -> "Register & Sign In"
                        else -> "Sign In to Go Backend"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (!isRegisterMode) {
                Spacer(modifier = Modifier.height(2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            email = "yunus@ips.local"
                            password = "User123!"
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Field User", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            email = "admin@ips.local"
                            password = "Admin123!"
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Admin", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
