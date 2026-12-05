scoreboard objectives add hc.deaths deathCount
scoreboard objectives add hc.state dummy
# add 0: 未設定なら0で初期化し、ゲームオーバー済みの状態は保持する
scoreboard players add #over hc.state 0
# 1人でも寝れば夜が明ける
gamerule players_sleeping_percentage 1
# F3の座標と、他の人の方向が分かるロケーターバーは使える状態にする
gamerule reduced_debug_info false
gamerule locator_bar true
