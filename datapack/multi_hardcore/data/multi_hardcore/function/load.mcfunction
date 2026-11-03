scoreboard objectives add hc.deaths deathCount
scoreboard objectives add hc.state dummy
# add 0: 未設定なら0で初期化し、ゲームオーバー済みの状態は保持する
scoreboard players add #over hc.state 0
# 1人でも寝れば夜が明ける
gamerule players_sleeping_percentage 1
# F3の座標を隠し、他の人の位置が分かるバーを消す
gamerule reduced_debug_info true
gamerule locator_bar false
