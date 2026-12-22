package pl.lewicowyt.notifier.ui

import androidx.annotation.IntRange
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/**
 * Suwak sterowany z zewnątrz: pokazuje zawsze [value] podane przez wołającego (np. bieżącą pozycję odtwarzania albo
 * zapisane ustawienie), a ruch użytkownika zgłasza przez [onValueChange].
 *
 * Material3 1.5 wycofał wariant `Slider(value = …)` na rzecz `Slider(state = …)`. Zalecane zastąpienie
 * `rememberSliderState(value)` ustawia wartość tylko raz — suwak przestałby nadążać za zmianami z zewnątrz (pozycja
 * dźwięku i filmu, wartość po zaokrągleniu w modelu). Ten składnik zachowuje dawne zachowanie: stan przypisany do
 * kroku i zakresu, a [value] wpisywane przy każdej rekompozycji — dokładnie tak, jak robiła to wycofana wersja.
 */
@Composable
internal fun ControlledSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    @IntRange(from = 0) steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val state = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    state.value = value
    Slider(
        state = state,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
    )
}
