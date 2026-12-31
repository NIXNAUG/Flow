package main

// t 返回中文或英文：用户在设置里选过就用选的，否则看系统语言。
func t(zh, en string) string {
	if chinese() {
		return zh
	}
	return en
}

func chinese() bool {
	switch get().Lang {
	case "zh":
		return true
	case "en":
		return false
	}
	return systemChinese()
}

// dark 界面现在是不是深色。
func dark() bool { return get().Theme == "dark" || get().Theme == "" && systemDark() }
