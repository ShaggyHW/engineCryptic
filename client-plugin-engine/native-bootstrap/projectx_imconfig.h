#pragma once

// ImGui's asserts guard its own invariants. Inside the game client a failed one must never stop the game with a modal
// dialog or an abort, so it is logged once per place and the frame carries on.
void projectx_imgui_assert_failed(const char *expression, const char *file, int line);

#define IM_ASSERT(_EXPR) ((_EXPR) ? (void)0 : projectx_imgui_assert_failed(#_EXPR, __FILE__, __LINE__))
