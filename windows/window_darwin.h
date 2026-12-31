#include <stdbool.h>

void flowRun(void);
void flowOpen(const char *url, bool dark);
void flowDark(bool dark);
void flowStatus(const char *json);
void flowNotify(const char *title, const char *text);
bool flowVisible(void);
bool flowConfirm(const char *title, const char *text, const char *yes, const char *no);
void flowEnd(void);
